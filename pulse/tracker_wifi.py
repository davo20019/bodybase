"""Optional companion launch mode. Uses Workout Tracker's existing service API.
No source, config, executable or launch agent in the other project is changed.
"""
import asyncio
from dataclasses import replace
from pulse_insights.platform_io import lock as acquire_lock
import os
import socket
import sys
import time

from workout_tracker import config
from workout_tracker.service import Service
from wifi_receiver import HOME, PORT, serve, credentials


class TrackerWithPulse(Service):
    def __init__(self, settings, db_path=None):
        # Only one source can fill the wrist pulse field in this process.
        super().__init__(replace(settings,heart_rate=None),db_path)

    def accept(self, bpm):
        if self._resting():
            self.pulse = (0,None)
        else:
            self._heart_rate(None,time.time(),{'heart_rate':bpm})

    async def run(self):
        host = (HOME/'address').read_text().strip()
        pem,_,token=credentials(HOME)
        print("Waiting for Wi-Fi heart rate. The dashboard can show pulse to other people on the LAN.")
        await asyncio.gather(serve(host,pem,token,consume=self.accept),super().run())


def main():
    address = (HOME/'address').read_text().strip()
    with (config.data_dir()/'tracker.lock').open('a') as lock:
        try:
            acquire_lock(lock, wait=False)
        except BlockingIOError:
            sys.exit("Workout Tracker is already open. Quit it between workouts, then try again.")
        with socket.socket() as probe:
            try:
                probe.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
                probe.bind((address,PORT))
            except OSError:
                sys.exit("Check the Mac Wi-Fi address and stop any standalone receiver first.")
        settings = config.load()
        with socket.socket() as probe:
            if probe.connect_ex(('127.0.0.1',settings.web_port)) == 0:
                sys.exit("A tracker dashboard is already running. Close it between workouts first.")
        os.umask(0o077)
        try:
            asyncio.run(TrackerWithPulse(settings).run())
        except KeyboardInterrupt:
            pass


if __name__ == '__main__':
    main()
