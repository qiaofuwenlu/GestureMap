#!/usr/bin/env python3
"""GestureMap 模拟器 ↔ 局域网真机 UDP 中转（联机验证用）。

背景：
    PICO 模拟器使用 QEMU user-mode NAT（10.0.2.x），只能访问宿主机回环地址 10.0.2.2，
    无法直连局域网真机（如 192.168.1.6）。本脚本运行在 PC 上监听 UDP 6650：
    - 收到模拟器（源地址为 127.0.0.1，经 NAT 映射）的包 → 转发给真机；
    - 收到真机的回包 → 转发回最近一次收到包的模拟器映射地址。

用法：
    python tools/emulator_udp_relay.py --device 192.168.1.6
    （模拟器验证包需预置 directDiscoverTargets=10.0.2.2:6650）

说明：中转脚本只转发，不解析/修改载荷；协议见 app/.../net/LanCoopProtocol.kt。
"""
import argparse
import select
import socket
import sys
import time

MAGIC = 0x474D5031  # "GMP1"
TYPE_NAMES = {
    1: "DISCOVER",
    2: "HOST_HERE",
    3: "JOIN",
    4: "WELCOME",
    5: "STATE",
    6: "HEARTBEAT",
    7: "LEAVE",
    8: "BYE",
}


def describe(data: bytes) -> str:
    if len(data) >= 6 and int.from_bytes(data[1:5], "big") == MAGIC:
        t = TYPE_NAMES.get(data[5], f"type{data[5]}")
        if data[5] == 5 and len(data) >= 10:
            seq = int.from_bytes(data[6:10], "big")
            return f"{t} seq={seq}"
        return t
    return f"raw({len(data)}B)"


def main() -> int:
    ap = argparse.ArgumentParser(description="GestureMap 模拟器 UDP 中转")
    ap.add_argument("--port", type=int, default=6650, help="PC 监听端口（默认 6650）")
    ap.add_argument("--device", default="192.168.1.6", help="真机 IP（默认 192.168.1.6）")
    ap.add_argument("--device-port", type=int, default=6650, help="真机端口（默认 6650）")
    args = ap.parse_args()

    device = (socket.gethostbyname(args.device), args.device_port)
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind(("0.0.0.0", args.port))
    print(f"[relay] listening udp 0.0.0.0:{args.port} -> device {device[0]}:{device[1]}", flush=True)

    emu_addr = None  # 最近一次模拟器经 NAT 映射后的源地址
    last_log = 0.0
    while True:
        try:
            readable, _, _ = select.select([sock], [], [], 1.0)
            if not readable:
                continue
            data, addr = sock.recvfrom(2048)
            now = time.time()
            if addr[0] == device[0] and addr[1] == device[1]:
                if emu_addr is None:
                    print(f"[dev->emu] drop {describe(data)} (no emulator seen yet)", flush=True)
                    continue
                sock.sendto(data, emu_addr)
                if data[5:6] != b"\x05" or now - last_log > 1.0:  # STATE 每 33ms 一条，节流日志
                    print(f"[dev->emu] {describe(data)} -> {emu_addr[0]}:{emu_addr[1]}", flush=True)
                    last_log = now
            else:
                emu_addr = addr
                sock.sendto(data, device)
                if data[5:6] != b"\x05" or now - last_log > 1.0:
                    print(f"[emu->dev] {describe(data)} from {addr[0]}:{addr[1]}", flush=True)
                    last_log = now
        except KeyboardInterrupt:
            print("[relay] stopped", flush=True)
            return 0
        except OSError as e:
            print(f"[relay] socket error: {e}", file=sys.stderr, flush=True)


if __name__ == "__main__":
    sys.exit(main())
