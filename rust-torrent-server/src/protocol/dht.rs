//! Mainline Kademlia DHT (BEP 5) implementation over UDP.
//! Enables trackerless Magnet peer discovery via KRPC (`ping`, `find_node`, `get_peers`, `announce_peer`).

use crate::protocol::bencode::{self, Value};
use crate::protocol::magnet::InfoHash;
use crate::protocol::wire::parse_compact_peers_v4;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4};
use std::sync::Arc;
use std::time::Duration;
use tokio::net::{lookup_host, UdpSocket};
use tokio::sync::{mpsc, RwLock};
use tokio::time::timeout;
use tracing::{debug, warn};

pub type NodeId = [u8; 20];

const BOOTSTRAP_NODES: &[&str] = &[
    "router.bittorrent.com:6881",
    "dht.transmissionbt.com:6881",
    "router.utorrent.com:6881",
    "dht.aelitis.com:6881",
    "dht.libtorrent.org:25401",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
pub struct CompactNode {
    pub id: NodeId,
    pub addr: SocketAddrV4,
}

impl CompactNode {
    pub fn parse_compact_nodes(bytes: &[u8]) -> Vec<Self> {
        bytes
            .chunks_exact(26)
            .filter_map(|chunk| {
                let mut id = [0u8; 20];
                id.copy_from_slice(&chunk[0..20]);
                let ip = Ipv4Addr::new(chunk[20], chunk[21], chunk[22], chunk[23]);
                let port = u16::from_be_bytes([chunk[24], chunk[25]]);
                if port == 0 || ip.is_unspecified() {
                    None
                } else {
                    Some(Self {
                        id,
                        addr: SocketAddrV4::new(ip, port),
                    })
                }
            })
            .collect()
    }
}

/// Computes the 160-bit XOR Kademlia distance between two node/info hashes.
pub fn xor_distance(a: &NodeId, b: &NodeId) -> [u8; 20] {
    let mut out = [0u8; 20];
    for i in 0..20 {
        out[i] = a[i] ^ b[i];
    }
    out
}

#[derive(Debug, Default)]
pub struct RoutingTable {
    pub self_id: NodeId,
    nodes: HashMap<NodeId, SocketAddrV4>,
}

impl RoutingTable {
    pub fn new(self_id: NodeId) -> Self {
        Self {
            self_id,
            nodes: HashMap::new(),
        }
    }

    pub fn insert(&mut self, node: CompactNode) {
        if node.id == self.self_id {
            return;
        }
        // Keep routing table bounded to 1280 active nodes
        if self.nodes.len() >= 1280 && !self.nodes.contains_key(&node.id) {
            return;
        }
        self.nodes.insert(node.id, node.addr);
    }

    pub fn len(&self) -> usize {
        self.nodes.len()
    }

    pub fn is_empty(&self) -> bool {
        self.nodes.is_empty()
    }

    pub fn closest_nodes(&self, target: &NodeId, limit: usize) -> Vec<CompactNode> {
        let mut all: Vec<(CompactNode, [u8; 20])> = self
            .nodes
            .iter()
            .map(|(&id, &addr)| (CompactNode { id, addr }, xor_distance(&id, target)))
            .collect();
        all.sort_by_key(|(_, dist)| *dist);
        all.into_iter().take(limit).map(|(n, _)| n).collect()
    }
}

#[derive(Debug)]
struct PendingQuery {
    tx: tokio::sync::oneshot::Sender<KrpcResponse>,
}

#[derive(Debug, Clone)]
pub struct KrpcResponse {
    pub sender_id: Option<NodeId>,
    pub token: Option<Vec<u8>>,
    pub nodes: Vec<CompactNode>,
    pub peers: Vec<SocketAddr>,
}

pub struct DhtNode {
    self_id: NodeId,
    socket: Arc<UdpSocket>,
    table: Arc<RwLock<RoutingTable>>,
    pending: Arc<RwLock<HashMap<Vec<u8>, PendingQuery>>>,
    shutdown_tx: Option<mpsc::Sender<()>>,
}

impl DhtNode {
    pub async fn start(bind_port: u16) -> std::io::Result<Arc<Self>> {
        let socket = Arc::new(UdpSocket::bind(("0.0.0.0", bind_port)).await?);
        let self_id: NodeId = rand::random();
        let table = Arc::new(RwLock::new(RoutingTable::new(self_id)));
        let pending: Arc<RwLock<HashMap<Vec<u8>, PendingQuery>>> =
            Arc::new(RwLock::new(HashMap::new()));
        let (shutdown_tx, mut shutdown_rx) = mpsc::channel::<()>(1);

        let node = Arc::new(Self {
            self_id,
            socket: socket.clone(),
            table: table.clone(),
            pending: pending.clone(),
            shutdown_tx: Some(shutdown_tx),
        });

        // Background UDP receiver loop
        let rx_socket = socket.clone();
        let rx_table = table.clone();
        let rx_pending = pending.clone();
        let rx_self_id = self_id;
        tokio::spawn(async move {
            let mut buf = vec![0u8; 4096];
            loop {
                tokio::select! {
                    _ = shutdown_rx.recv() => break,
                    res = rx_socket.recv_from(&mut buf) => {
                        match res {
                            Ok((len, src)) => {
                                handle_incoming_packet(
                                    &buf[..len],
                                    src,
                                    rx_self_id,
                                    &rx_socket,
                                    &rx_table,
                                    &rx_pending,
                                ).await;
                            }
                            Err(e) => {
                                warn!("DHT socket recv error: {e}");
                                tokio::time::sleep(Duration::from_millis(50)).await;
                            }
                        }
                    }
                }
            }
        });

        // Async bootstrap against well-known Mainline DHT routers
        let boot_node = node.clone();
        tokio::spawn(async move {
            boot_node.bootstrap().await;
        });

        Ok(node)
    }

    pub async fn node_count(&self) -> usize {
        self.table.read().await.len()
    }

    pub async fn bootstrap(&self) {
        for &router in BOOTSTRAP_NODES {
            if let Ok(Ok(addrs)) = timeout(Duration::from_secs(3), lookup_host(router)).await {
                if let Some(SocketAddr::V4(v4)) = addrs.into_iter().find(|a| a.is_ipv4()) {
                    if let Ok(resp) = self.query_find_node(v4, self.self_id).await {
                        let mut tbl = self.table.write().await;
                        for n in resp.nodes {
                            tbl.insert(n);
                        }
                    }
                }
            }
        }
        debug!("DHT bootstrap finished with {} nodes", self.node_count().await);
    }

    /// Iterative Kademlia `get_peers` lookup for a BitTorrent `info_hash`.
    /// Discovers peers even when a Magnet link has zero working trackers.
    pub async fn get_peers(&self, info_hash: InfoHash, listen_port: u16) -> Vec<SocketAddr> {
        let mut discovered_peers: HashSet<SocketAddr> = HashSet::new();
        let mut queried: HashSet<SocketAddrV4> = HashSet::new();

        // Seed frontier from routing table; if table is empty, try bootstrap routers directly.
        let mut frontier: Vec<CompactNode> = self.table.read().await.closest_nodes(&info_hash, 24);
        if frontier.is_empty() {
            self.bootstrap().await;
            frontier = self.table.read().await.closest_nodes(&info_hash, 24);
        }

        // Up to 6 iterative rounds of parallel `get_peers` (12 concurrent queries/round)
        for _round in 0..6 {
            let batch: Vec<CompactNode> = frontier
                .iter()
                .filter(|n| !queried.contains(&n.addr))
                .take(12)
                .copied()
                .collect();
            if batch.is_empty() {
                break;
            }

            let mut handles = Vec::new();
            for node in batch {
                queried.insert(node.addr);
                let socket = self.socket.clone();
                let pending = self.pending.clone();
                let self_id = self.self_id;
                handles.push(tokio::spawn(async move {
                    let res = send_get_peers_query(&socket, &pending, self_id, node.addr, info_hash).await;
                    (node.addr, res)
                }));
            }

            let mut next_candidates = Vec::new();
            for h in handles {
                if let Ok((addr, Ok(resp))) = h.await {
                    for p in &resp.peers {
                        discovered_peers.insert(*p);
                    }
                    if listen_port > 0 {
                        if let Some(token) = resp.token {
                            // Announce ourselves so incoming seeders can also connect back
                            let _ = self.send_announce_peer(addr, info_hash, listen_port, &token).await;
                        }
                    }
                    let mut tbl = self.table.write().await;
                    for n in resp.nodes {
                        tbl.insert(n);
                        if !queried.contains(&n.addr) {
                            next_candidates.push(n);
                        }
                    }
                }
            }

            if discovered_peers.len() >= 200 {
                break;
            }
            frontier.extend(next_candidates);
            frontier.sort_by_key(|n| xor_distance(&n.id, &info_hash));
            frontier.truncate(48);
        }

        discovered_peers.into_iter().collect()
    }

    async fn query_find_node(
        &self,
        addr: SocketAddrV4,
        target: NodeId,
    ) -> Result<KrpcResponse, ()> {
        let tx_id: [u8; 2] = rand::random();
        let pkt = encode_krpc_find_node(&tx_id, &self.self_id, &target);
        send_krpc_and_wait(&self.socket, &self.pending, addr, &tx_id, &pkt).await
    }

    async fn send_announce_peer(
        &self,
        addr: SocketAddrV4,
        info_hash: InfoHash,
        port: u16,
        token: &[u8],
    ) -> Result<(), ()> {
        let tx_id: [u8; 2] = rand::random();
        let pkt = encode_krpc_announce_peer(&tx_id, &self.self_id, &info_hash, port, token);
        let _ = self.socket.send_to(&pkt, SocketAddr::V4(addr)).await;
        Ok(())
    }
}

impl Drop for DhtNode {
    fn drop(&mut self) {
        if let Some(tx) = self.shutdown_tx.take() {
            let _ = tx.try_send(());
        }
    }
}

async fn send_get_peers_query(
    socket: &Arc<UdpSocket>,
    pending: &Arc<RwLock<HashMap<Vec<u8>, PendingQuery>>>,
    self_id: NodeId,
    addr: SocketAddrV4,
    info_hash: InfoHash,
) -> Result<KrpcResponse, ()> {
    let tx_id: [u8; 2] = rand::random();
    let pkt = encode_krpc_get_peers(&tx_id, &self_id, &info_hash);
    send_krpc_and_wait(socket, pending, addr, &tx_id, &pkt).await
}

async fn send_krpc_and_wait(
    socket: &Arc<UdpSocket>,
    pending: &Arc<RwLock<HashMap<Vec<u8>, PendingQuery>>>,
    addr: SocketAddrV4,
    tx_id: &[u8],
    pkt: &[u8],
) -> Result<KrpcResponse, ()> {
    let (tx, rx) = tokio::sync::oneshot::channel();
    {
        pending
            .write()
            .await
            .insert(tx_id.to_vec(), PendingQuery { tx });
    }
    if socket.send_to(pkt, SocketAddr::V4(addr)).await.is_err() {
        pending.write().await.remove(tx_id);
        return Err(());
    }
    let result = timeout(Duration::from_millis(1500), rx).await;
    pending.write().await.remove(tx_id);
    match result {
        Ok(Ok(resp)) => Ok(resp),
        _ => Err(()),
    }
}

async fn handle_incoming_packet(
    data: &[u8],
    src: SocketAddr,
    self_id: NodeId,
    socket: &Arc<UdpSocket>,
    table: &Arc<RwLock<RoutingTable>>,
    pending: &Arc<RwLock<HashMap<Vec<u8>, PendingQuery>>>,
) {
    let Ok(val) = bencode::decode(data) else {
        return;
    };
    let Some(msg_type) = val.dict_get(b"y").and_then(|v| v.as_bytes()) else {
        return;
    };
    let Some(tx_id) = val.dict_get(b"t").and_then(|v| v.as_bytes()) else {
        return;
    };

    match msg_type {
        b"r" => {
            // Response to one of our outgoing KRPC queries
            if let Some(r_dict) = val.dict_get(b"r") {
                let parsed = parse_krpc_response(r_dict);
                if let (Some(sid), SocketAddr::V4(v4)) = (parsed.sender_id, src) {
                    table.write().await.insert(CompactNode { id: sid, addr: v4 });
                }
                if let Some(p) = pending.write().await.remove(tx_id) {
                    let _ = p.tx.send(parsed);
                }
            }
        }
        b"q" => {
            // Incoming ping/find_node from other DHT nodes — respond politely to stay healthy in DHT
            let query = val.dict_get(b"q").and_then(|v| v.as_bytes());
            if query == Some(b"ping") {
                let pong = encode_krpc_pong(tx_id, &self_id);
                let _ = socket.send_to(&pong, src).await;
            }
        }
        _ => {}
    }
}

pub fn parse_krpc_response(r_dict: &Value) -> KrpcResponse {
    let sender_id = r_dict
        .dict_get(b"id")
        .and_then(|v| v.as_bytes())
        .and_then(|b| <[u8; 20]>::try_from(b).ok());
    let token = r_dict
        .dict_get(b"token")
        .and_then(|v| v.as_bytes())
        .map(|b| b.to_vec());
    let nodes = r_dict
        .dict_get(b"nodes")
        .and_then(|v| v.as_bytes())
        .map(CompactNode::parse_compact_nodes)
        .unwrap_or_default();

    let mut peers = Vec::new();
    if let Some(values) = r_dict.dict_get(b"values").and_then(|v| v.as_list()) {
        for item in values {
            if let Some(bytes) = item.as_bytes() {
                peers.extend(parse_compact_peers_v4(bytes));
            }
        }
    }

    KrpcResponse {
        sender_id,
        token,
        nodes,
        peers,
    }
}

pub fn encode_krpc_find_node(tx_id: &[u8], self_id: &NodeId, target: &NodeId) -> Vec<u8> {
    let mut a = BTreeMap::new();
    a.insert(b"id".to_vec(), Value::Bytes(self_id.to_vec()));
    a.insert(b"target".to_vec(), Value::Bytes(target.to_vec()));

    let mut root = BTreeMap::new();
    root.insert(b"t".to_vec(), Value::Bytes(tx_id.to_vec()));
    root.insert(b"y".to_vec(), Value::Bytes(b"q".to_vec()));
    root.insert(b"q".to_vec(), Value::Bytes(b"find_node".to_vec()));
    root.insert(b"a".to_vec(), Value::Dict(a));
    Value::Dict(root).encode()
}

pub fn encode_krpc_get_peers(tx_id: &[u8], self_id: &NodeId, info_hash: &InfoHash) -> Vec<u8> {
    let mut a = BTreeMap::new();
    a.insert(b"id".to_vec(), Value::Bytes(self_id.to_vec()));
    a.insert(b"info_hash".to_vec(), Value::Bytes(info_hash.to_vec()));

    let mut root = BTreeMap::new();
    root.insert(b"t".to_vec(), Value::Bytes(tx_id.to_vec()));
    root.insert(b"y".to_vec(), Value::Bytes(b"q".to_vec()));
    root.insert(b"q".to_vec(), Value::Bytes(b"get_peers".to_vec()));
    root.insert(b"a".to_vec(), Value::Dict(a));
    Value::Dict(root).encode()
}

pub fn encode_krpc_announce_peer(
    tx_id: &[u8],
    self_id: &NodeId,
    info_hash: &InfoHash,
    port: u16,
    token: &[u8],
) -> Vec<u8> {
    let mut a = BTreeMap::new();
    a.insert(b"id".to_vec(), Value::Bytes(self_id.to_vec()));
    a.insert(b"info_hash".to_vec(), Value::Bytes(info_hash.to_vec()));
    a.insert(b"port".to_vec(), Value::Int(port as i64));
    a.insert(b"token".to_vec(), Value::Bytes(token.to_vec()));

    let mut root = BTreeMap::new();
    root.insert(b"t".to_vec(), Value::Bytes(tx_id.to_vec()));
    root.insert(b"y".to_vec(), Value::Bytes(b"q".to_vec()));
    root.insert(b"q".to_vec(), Value::Bytes(b"announce_peer".to_vec()));
    root.insert(b"a".to_vec(), Value::Dict(a));
    Value::Dict(root).encode()
}

pub fn encode_krpc_pong(tx_id: &[u8], self_id: &NodeId) -> Vec<u8> {
    let mut r = BTreeMap::new();
    r.insert(b"id".to_vec(), Value::Bytes(self_id.to_vec()));

    let mut root = BTreeMap::new();
    root.insert(b"t".to_vec(), Value::Bytes(tx_id.to_vec()));
    root.insert(b"y".to_vec(), Value::Bytes(b"r".to_vec()));
    root.insert(b"r".to_vec(), Value::Dict(r));
    Value::Dict(root).encode()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn xor_routing_table_orders_closest() {
        let self_id = [0u8; 20];
        let mut table = RoutingTable::new(self_id);
        let mut far = [0u8; 20];
        far[0] = 0x80;
        let mut near = [0u8; 20];
        near[19] = 0x05;

        table.insert(CompactNode {
            id: far,
            addr: "1.2.3.4:6881".parse().unwrap(),
        });
        table.insert(CompactNode {
            id: near,
            addr: "5.6.7.8:6881".parse().unwrap(),
        });

        let target = [0u8; 20];
        let closest = table.closest_nodes(&target, 2);
        assert_eq!(closest[0].id, near);
        assert_eq!(closest[1].id, far);
    }

    #[test]
    fn krpc_get_peers_encodes_valid_bencode() {
        let pkt = encode_krpc_get_peers(b"aa", &[1u8; 20], &[2u8; 20]);
        let decoded = bencode::decode(&pkt).unwrap();
        assert_eq!(decoded.dict_get(b"q").and_then(|v| v.as_str()), Some("get_peers"));
        assert_eq!(decoded.dict_get(b"y").and_then(|v| v.as_str()), Some("q"));
    }
}
