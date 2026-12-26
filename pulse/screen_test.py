"""Receive and count BLE heart-rate notifications. No pulse values are saved or printed."""
import argparse
import asyncio
import time
from connect_watch import HR_SERVICE, options, ble


class Stats:
    def __init__(self, now):
        self.started = self.last = self.last_valid = now
        self.count = self.valid = 0
        self.gap = self.no_signal = 0.0

    def add(self, now, present):
        self.count += 1
        self.gap = max(self.gap, now - self.last)
        self.last = now
        if present:
            self.valid += 1
            self.no_signal = max(self.no_signal, now - self.last_valid)
            self.last_valid = now

    def report(self, now):
        return (f"{now-self.started:.1f}s  notifications={self.count}  usable={self.valid}  "
                f"longest_packet_gap={max(self.gap, now-self.last):.2f}s  "
                f"longest_signal_gap={max(self.no_signal, now-self.last_valid):.2f}s")


async def run(name):
    found = []
    for _ in range(24):
        all_devices = await ble.BleakScanner.discover(timeout=5, return_adv=True, service_uuids=[HR_SERVICE])
        found = [(dev, s) for dev, s in options(all_devices)
                 if not name or name in (s, dev.name)]
        if found:
            break
    if not found:
        raise RuntimeError("No matching watch. Check that Workout Pulse says Ready and try again.")
    if not name:
        for i, (_, s) in enumerate(found, 1):
            print(i, s)
        choice = input("Select only your own watch by number: ")
        if choice not in [str(i+1) for i in range(len(found))]:
            return
        dev = found[int(choice)-1][0]
    elif len(found) == 1:
        dev = found[0][0]
    else:
        raise RuntimeError("Multiple matching devices.")
    seen = asyncio.Event()
    stats = None
    def receive(_, packet):
        try:
            present = bool(ble.heart_rate(packet))
        except ValueError:
            return
        if present:
            seen.set()
        if stats is not None:
            stats.add(time.monotonic(), present)

    async with ble.BleakClient(dev, timeout=20) as client:
        print("Connected. Approve the Mac on the watch.")
        await client.start_notify(ble.HEART_RATE, receive)
        await asyncio.wait_for(seen.wait(), timeout=100)
        print("Signal received. Let the screen turn off. Starting in 25 seconds.")
        await asyncio.sleep(25)
        stats = Stats(time.monotonic())
        print("Begin 10-minute check", time.strftime("%H:%M:%S"))
        for i in range(1, 11):
            await asyncio.sleep(max(0, stats.started + i*60 - time.monotonic()))
            print(stats.report(time.monotonic()))
            if not client.is_connected:
                raise RuntimeError("Disconnected. Test incomplete.")
        print("Test ended", time.strftime("%H:%M:%S"))


if __name__ == '__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--name')
    asyncio.run(run(p.parse_args().name))
