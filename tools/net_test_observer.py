"""PC 端临时观察者脚本：验证 PICO 真机主机的 UDP 广播发现 + JOIN + STATE 同步。

用法：python tools/net_test_observer.py [--broadcast 255.255.255.255] [--port 6650] [--target 192.168.1.6]
协议：magic b"GMP1" + version(1) + type(1)，STATE 载荷见 docs/multiplayer-sync.md。
"""
import argparse
import socket
import struct
import time

MAGIC = 0x474D5031
VERSION = 1
T_DISCOVER, T_HOST_HERE, T_JOIN, T_WELCOME, T_STATE, T_HEARTBEAT, T_LEAVE, T_BYE = range(1, 9)


def packet(t: int, payload: bytes = b"") -> bytes:
    return struct.pack(">IBB", MAGIC, VERSION, t) + payload


def parse(data: bytes):
    if len(data) < 6:
        return None
    magic, ver, t = struct.unpack(">IBB", data[:6])
    if magic != MAGIC or ver != VERSION:
        return None
    return t, data[6:]


def decode_state(payload: bytes):
    if len(payload) < 84:
        return None
    seq = struct.unpack(">i", payload[:4])[0]
    vals = struct.unpack(">19f", payload[4:4 + 76])
    flags = payload[80]
    render_style, city, region = payload[81], payload[82], payload[83]
    return seq, vals, flags, (render_style, city, region)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--broadcast", default="255.255.255.255")
    ap.add_argument("--port", type=int, default=6650)
    ap.add_argument("--target", default="")
    ap.add_argument("--seconds", type=float, default=4.0)
    args = ap.parse_args()

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    sock.settimeout(0.4)

    # 1) 发现主机
    host = None
    t0 = time.time()
    while time.time() - t0 < 3.0 and host is None:
        targets = [args.broadcast]
        if args.target:
            targets.append(args.target)
        for tgt in targets:
            sock.sendto(packet(T_DISCOVER), (tgt, args.port))
        deadline = time.time() + 0.3
        while time.time() < deadline:
            try:
                data, addr = sock.recvfrom(512)
            except socket.timeout:
                break
            p = parse(data)
            if p and p[0] == T_HOST_HERE:
                host = addr
                print(f"[OK] HOST_HERE from {addr}")
                break
    if host is None:
        print("[FAIL] no host reply")
        return 1

    # 2) JOIN
    sock.sendto(packet(T_JOIN), host)
    state_count = 0
    last_seq = None
    snapshots = []
    t1 = time.time()
    next_hb = 0.0
    while time.time() - t1 < args.seconds:
        if time.time() >= next_hb:
            sock.sendto(packet(T_HEARTBEAT), host)
            next_hb = time.time() + 1.0
        try:
            data, addr = sock.recvfrom(512)
        except socket.timeout:
            continue
        p = parse(data)
        if not p:
            continue
        t, payload = p
        if t in (T_WELCOME,):
            print(f"[OK] WELCOME from {addr}")
        elif t == T_STATE:
            st = decode_state(payload)
            if st:
                seq, vals, flags, enums = st
                state_count += 1
                if seq != last_seq:
                    print(f"[OK] STATE seq={seq} zoom={vals[7]:.3f} basePos=({vals[0]:.3f},{vals[1]:.3f},{vals[2]:.3f}) "
                          f"flags={flags} enums={enums}")
                    snapshots.append((seq, vals, flags, enums))
                    last_seq = seq
        elif t == T_BYE:
            print("[OK] BYE")
            break

    sock.sendto(packet(T_LEAVE), host)
    print(f"[RESULT] host={host} state_packets={state_count} distinct={len(snapshots)}")
    return 0 if state_count > 0 else 2


if __name__ == "__main__":
    raise SystemExit(main())
