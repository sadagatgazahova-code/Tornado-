#!/bin/bash

# ==========================================
# ЦВЕТА И СТИЛИ ОФОРМЛЕНИЯ
# ==========================================
RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
BLUE='\033[0;34m'
PURPLE='\033[0;35m'
CYAN='\033[0;36m'
BOLD='\033[1m'
NC='\033[0m'

# ==========================================
# ПУТИ И КОНФИГУРАЦИЯ
# ==========================================
MY_LINUX_DIR="./my_linux"
PROOT="$MY_LINUX_DIR/proot"
ROOTFS="$MY_LINUX_DIR/ubuntu-fs"

XRAY_BIN="./xray"
XRAY_CONFIG="config.json"
XRAY_LOG="xray_output.log"

SSH_PORT="20413"
CONTAINER_DIR="/home/container"

# Конфигурация MagFlow Zero-Disk Relay
MAGFLOW_BIN="${MAGFLOW_BIN:-./magflow-server}"
MAGFLOW_PORT="${MAGFLOW_PORT:-20833}"
MAGFLOW_BT_PORT="${MAGFLOW_BT_PORT:-20933}"
MAGFLOW_RAM_CACHE_MB="${MAGFLOW_RAM_CACHE_MB:-128}"
MAGFLOW_WORKERS="${MAGFLOW_WORKERS:-4}"
MAGFLOW_TOKEN="${MAGFLOW_TOKEN:-}"
MAGFLOW_LOG="magflow.log"

PROOT_CMD="$PROOT -r $ROOTFS -0 \
    -b /dev \
    -b /proc \
    -b /sys \
    -b /etc/resolv.conf \
    -b .:/container \
    -b $CONTAINER_DIR:/root \
    -w /container"

# ==========================================
# БЫСТРЫЕ ФУНКЦИИ BASH (ЧЕРЕЗ /proc, БЕЗ PYTHON)
# ==========================================
draw_banner() {
    clear 2>/dev/null || true
    echo -e "${CYAN}${BOLD}"
    echo "=========================================================="
    echo "   🚀 МЕНЕДЖЕР СЕРВЕРА (Xray + PRoot + SSH + MagFlow)     "
    echo "=========================================================="
    echo -e "${NC}"
}

find_pid_by_cmd() {
    local pattern="$1"
    local pid_dir pid cmd
    for pid_dir in /proc/[0-9]*; do
        pid="${pid_dir#/proc/}"
        [ "$pid" -eq "$$" ] 2>/dev/null && continue
        if [ -r "$pid_dir/cmdline" ]; then
            cmd=$(tr '\0' ' ' < "$pid_dir/cmdline" 2>/dev/null)
            if [[ "$cmd" == *"$pattern"* ]]; then
                echo "$pid"
                return 0
            fi
        fi
    done
    return 1
}

kill_by_cmd() {
    local pattern="$1"
    local sig="${2:--9}"
    local pid_dir pid cmd killed=1
    for pid_dir in /proc/[0-9]*; do
        pid="${pid_dir#/proc/}"
        [ "$pid" -eq "$$" ] 2>/dev/null && continue
        if [ -r "$pid_dir/cmdline" ]; then
            cmd=$(tr '\0' ' ' < "$pid_dir/cmdline" 2>/dev/null)
            if [[ "$cmd" == *"$pattern"* ]]; then
                kill "$sig" "$pid" 2>/dev/null && killed=0
            fi
        fi
    done
    return $killed
}

wait_for_cmd() {
    local pattern="$1"
    local max_tries="${2:-30}"
    local i=0
    while [ $i -lt $max_tries ]; do
        if find_pid_by_cmd "$pattern" > /dev/null; then
            return 0
        fi
        sleep 0.1
        i=$((i + 1))
    done
    return 1
}

wait_for_magflow_health() {
    local max_tries="${1:-40}"
    local i=0
    local url="http://127.0.0.1:${MAGFLOW_PORT}/api/health"
    while [ $i -lt $max_tries ]; do
        # Если процесс уже умер — сразу выходим без ожидания
        if ! find_pid_by_cmd "magflow-server" > /dev/null; then
            return 1
        fi
        if command -v curl >/dev/null 2>&1; then
            local auth_args=()
            [ -n "$MAGFLOW_TOKEN" ] && auth_args=(-H "Authorization: Bearer $MAGFLOW_TOKEN")
            if curl -sf --max-time 1 "${auth_args[@]}" "$url" 2>/dev/null | grep -q '"status":"ok"'; then
                return 0
            fi
        else
            # Без curl проверяем, что процесс стабильно жив > 1с
            if [ $i -ge 10 ]; then
                return 0
            fi
        fi
        sleep 0.15
        i=$((i + 1))
    done
    return 1
}

check_requirements() {
    local missing=0
    [ ! -f "$XRAY_BIN" ]    && echo -e "${RED}❌ Ошибка: Бинарник Xray не найден ($XRAY_BIN)${NC}" && missing=1
    [ ! -f "$XRAY_CONFIG" ] && echo -e "${RED}❌ Ошибка: Конфиг Xray не найден ($XRAY_CONFIG)${NC}" && missing=1
    [ ! -f "$PROOT" ]       && echo -e "${RED}❌ Ошибка: Бинарник PRoot не найден ($PROOT)${NC}" && missing=1
    [ ! -d "$ROOTFS" ]      && echo -e "${RED}❌ Ошибка: Директория RootFS не найдена ($ROOTFS)${NC}" && missing=1

    if [ $missing -eq 1 ]; then
        echo -e "${YELLOW}Пожалуйста, проверьте наличие всех файлов перед запуском.${NC}"
        exit 1
    fi
}

# ==========================================
# ЗАПУСК MAGFLOW С ЗАЩИТОЙ ОТ SEGFAULT
# ==========================================
start_magflow() {
    echo -e "\n${BOLD}${PURPLE}[4/4] ⚡ Запуск торрент-сервера (MagFlow Zero-Disk)...${NC}"

    if [ ! -f "$MAGFLOW_BIN" ]; then
        echo -e "${RED}  ✗ Бинарник не найден: $MAGFLOW_BIN${NC}"
        return 1
    fi

    chmod +x "$MAGFLOW_BIN" 2>/dev/null || true
    kill_by_cmd "magflow-server" -9
    rm -f "$MAGFLOW_LOG"

    # Безопасные лимиты для контейнерных хостингов (Pterodactyl / Aurorix)
    ulimit -n 8192 2>/dev/null || true
    ulimit -s 8192 2>/dev/null || true
    export MAGFLOW_WORKERS="$MAGFLOW_WORKERS"
    export RUST_BACKTRACE=1

    local magflow_args=(
        serve
        --bind "0.0.0.0:${MAGFLOW_PORT}"
        --bt-port "${MAGFLOW_BT_PORT}"
        --ram-cache-mb "${MAGFLOW_RAM_CACHE_MB}"
    )
    if [ -n "$MAGFLOW_TOKEN" ]; then
        magflow_args+=(--token "$MAGFLOW_TOKEN")
    fi

    # 1. Быстрая проверка бинарника на хосте (--version)
    local run_mode="host"
    local ver_out=""
    ver_out=$("$MAGFLOW_BIN" --version 2>&1)
    local rc=$?

    if [ $rc -ne 0 ]; then
        echo -e "${YELLOW}  ⚠️ Прямой запуск вернул код $rc (архитектура: $(uname -m)). Пробуем запуск через PRoot...${NC}"
        local proot_bin="/container/${MAGFLOW_BIN#./}"
        ver_out=$($PROOT_CMD "$proot_bin" --version 2>&1)
        rc=$?
        if [ $rc -eq 0 ]; then
            run_mode="proot"
        else
            echo -e "${RED}  ✗ Бинарник MagFlow не может стартовать (код $rc)!${NC}"
            if [ $rc -eq 139 ]; then
                echo -e "${YELLOW}  ℹ️ Код 139 = Segmentation fault. Пересоберите бинарник из обновлённого GitHub Actions (static non-PIE musl + 4 MiB stack) и замените ./magflow-server.${NC}"
            fi
            echo -e "${YELLOW}  ℹ️ Диагностика: $(uname -a) | размер файла: $(wc -c < "$MAGFLOW_BIN" 2>/dev/null) байт${NC}"
            [ -n "$ver_out" ] && echo -e "${YELLOW}  ℹ️ Вывод: $ver_out${NC}"
            return 1
        fi
    fi

    # 2. Фоновый запуск (на хосте или через PRoot)
    if [ "$run_mode" = "host" ]; then
        nohup "$MAGFLOW_BIN" "${magflow_args[@]}" > "$MAGFLOW_LOG" 2>&1 &
    else
        local proot_bin="/container/${MAGFLOW_BIN#./}"
        nohup $PROOT_CMD env MAGFLOW_WORKERS="$MAGFLOW_WORKERS" RUST_BACKTRACE=1 "$proot_bin" "${magflow_args[@]}" > "$MAGFLOW_LOG" 2>&1 &
    fi

    # 3. Проверка реальной готовности HTTP API (/api/health)
    if wait_for_magflow_health 40; then
        local M_PID
        M_PID=$(find_pid_by_cmd "magflow-server")
        echo -e "${GREEN}  ✓ MagFlow запущен ($run_mode, PID: $M_PID) | HTTP: ${BOLD}$MAGFLOW_PORT${NC}${GREEN} | BT: $MAGFLOW_BT_PORT | RAM: ${MAGFLOW_RAM_CACHE_MB}MB | Лог: $MAGFLOW_LOG${NC}"
        return 0
    else
        echo -e "${RED}  ✗ Ошибка запуска MagFlow! Последние строки лога ($MAGFLOW_LOG):${NC}"
        if [ -s "$MAGFLOW_LOG" ]; then
            tail -n 20 "$MAGFLOW_LOG"
        else
            echo -e "${YELLOW}  (лог пуст — вероятна аварийная остановка / несовместимый бинарник)${NC}"
        fi
        return 1
    fi
}

# ==========================================
# ОСНОВНЫЕ ДЕЙСТВИЯ
# ==========================================
start_services() {
    draw_banner
    check_requirements
    chmod +x "$XRAY_BIN" "$PROOT"

    local all_ok=1

    # [1/4] XRAY
    echo -e "${BOLD}${PURPLE}[1/4] 🌐 Запуск VPN (Xray)...${NC}"
    kill_by_cmd "$XRAY_BIN" -9
    nohup "$XRAY_BIN" run -c "$XRAY_CONFIG" > "$XRAY_LOG" 2>&1 &
    if wait_for_cmd "$XRAY_BIN" 25; then
        local XRAY_PID
        XRAY_PID=$(find_pid_by_cmd "$XRAY_BIN")
        echo -e "${GREEN}  ✓ Xray запущен в фоне (PID: $XRAY_PID) | Лог: $XRAY_LOG${NC}"
    else
        echo -e "${RED}  ✗ Ошибка запуска Xray! Проверьте $XRAY_LOG${NC}"
        all_ok=0
    fi

    # [2/4] PROOT
    echo -e "\n${BOLD}${PURPLE}[2/4] 🐧 Инициализация PRoot системы...${NC}"
    echo -e "${GREEN}  ✓ Окружение PRoot готово к работе${NC}"

    # [3/4] DROPBEAR SSH
    echo -e "\n${BOLD}${PURPLE}[3/4] 🔑 Запуск SSH сервера (Dropbear) внутри PRoot...${NC}"
    kill_by_cmd "dropbear" -9
    $PROOT_CMD /bin/bash -c "dropbear -R -p $SSH_PORT" > /dev/null 2>&1 &
    if wait_for_cmd "dropbear" 30; then
        local D_PID
        D_PID=$(find_pid_by_cmd "dropbear")
        echo -e "${GREEN}  ✓ SSH (Dropbear) запущен на порту: ${BOLD}$SSH_PORT${NC}${GREEN} (PID: $D_PID)${NC}"
    else
        echo -e "${YELLOW}  ⚠️ Внимание: Dropbear не стартовал (убедитесь, что он установлен в RootFS).${NC}"
    fi

    # [4/4] MAGFLOW
    if ! start_magflow; then
        all_ok=0
    fi

    echo ""
    if [ $all_ok -eq 1 ]; then
        echo -e "${GREEN}${BOLD}==========================================================${NC}"
        echo -e "${GREEN}${BOLD}🎉 ВСЕ СЕРВИСЫ УСПЕШНО ЗАПУЩЕНЫ!${NC}"
        echo -e "${GREEN}${BOLD}==========================================================${NC}"
    else
        echo -e "${YELLOW}${BOLD}==========================================================${NC}"
        echo -e "${YELLOW}${BOLD}⚠️ ЗАПУСК ЗАВЕРШЁН С ОШИБКАМИ (см. сообщения выше)${NC}"
        echo -e "${YELLOW}${BOLD}==========================================================${NC}"
    fi
    echo -e " • Для входа в консоль Ubuntu:  ${CYAN}./start.sh --shell${NC}"
    echo -e " • Для просмотра логов MagFlow: ${CYAN}./start.sh --logs${NC}"
    echo -e " • Для проверки статуса:        ${CYAN}./start.sh --status${NC}"
    echo -e " • Для остановки всех служб:    ${CYAN}./start.sh --stop${NC}"
}

stop_services() {
    echo -e "${YELLOW}🛑 Остановка всех служб...${NC}"
    kill_by_cmd "magflow-server" -15 && sleep 0.3
    kill_by_cmd "magflow-server" -9
    kill_by_cmd "dropbear" -9
    kill_by_cmd "$XRAY_BIN" -9
    echo -e "${GREEN}✓ Все службы остановлены.${NC}"
}

show_status() {
    echo -e "${CYAN}${BOLD}📊 Статус служб:${NC}"
    for svc in "xray:$XRAY_BIN" "dropbear:dropbear" "magflow:magflow-server"; do
        local name="${svc%%:*}"
        local pat="${svc#*:}"
        local pid
        if pid=$(find_pid_by_cmd "$pat"); then
            echo -e "  ${GREEN}● $name${NC} — работает (PID: $pid)"
        else
            echo -e "  ${RED}○ $name${NC} — остановлен"
        fi
    done
}

case "${1:-}" in
    --shell)
        exec $PROOT_CMD /bin/bash -l
        ;;
    --logs)
        [ -f "$MAGFLOW_LOG" ] && tail -f "$MAGFLOW_LOG" || echo "Лог $MAGFLOW_LOG ещё не создан."
        ;;
    --stop)
        stop_services
        ;;
    --status)
        show_status
        ;;
    *)
        start_services
        ;;
esac
