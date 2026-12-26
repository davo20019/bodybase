"""Private, idempotent receiver for the Pixel's A&D cuff."""
import time
from reading_store import store_reading

FIELDS = {'kind', 'at', 'systolic', 'diastolic', 'pulse', 'irregular', 'source'}


def store_pressure(root, record):
    if (type(record) is not dict or set(record) != FIELDS
            or record['kind'] != 'pressure-v1' or record['source'] != 'A&D UA-651BLE'):
        raise ValueError
    at, sys, dia, pulse = (record[k] for k in ('at', 'systolic', 'diastolic', 'pulse'))
    if (type(at) is not int or not 0 < at <= time.time_ns() // 1000000 + 120000
            or type(sys) is not int or type(dia) is not int or not 0 < dia < sys <= 65535
            or (pulse is not None and (type(pulse) is not int or not 0 < pulse <= 65535))
            or (record['irregular'] is not None and type(record['irregular']) is not bool)):
        raise ValueError
    store_reading(root / 'pressure', record)
