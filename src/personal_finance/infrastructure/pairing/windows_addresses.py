"""Перечень адресов из IP Helper Windows без DNS и сетевых запросов."""

import ctypes
import socket
import sys

from personal_finance.infrastructure.pairing.protocol import is_private_lan

_NO_ERROR = 0
_ERROR_INSUFFICIENT_BUFFER = 122
_UNAVAILABLE = 0x0008 | 0x0040 | 0x0080


class _AddressRow(ctypes.Structure):
    _fields_ = [
        ("address", ctypes.c_uint32),
        ("index", ctypes.c_uint32),
        ("mask", ctypes.c_uint32),
        ("broadcast", ctypes.c_uint32),
        ("reassembly_size", ctypes.c_uint32),
        ("reserved", ctypes.c_uint16),
        ("kind", ctypes.c_uint16),
    ]


def private_windows_addresses() -> tuple[str, ...]:
    if sys.platform != "win32":
        return ()
    try:
        ip_helper = ctypes.WinDLL("iphlpapi.dll", winmode=0x800)
    except OSError:
        return ()
    get_table = ip_helper.GetIpAddrTable
    get_table.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_uint32), ctypes.c_int]
    get_table.restype = ctypes.c_uint32
    size = ctypes.c_uint32()
    if get_table(None, ctypes.byref(size), 0) != _ERROR_INSUFFICIENT_BUFFER:
        return ()
    for _ in range(2):
        if not ctypes.sizeof(ctypes.c_uint32) <= size.value <= 1024 * 1024:
            return ()
        data = ctypes.create_string_buffer(size.value)
        status = get_table(data, ctypes.byref(size), 0)
        if status == _NO_ERROR:
            return _addresses(data.raw)
        if status != _ERROR_INSUFFICIENT_BUFFER:
            break
    return ()


def _addresses(data: bytes) -> tuple[str, ...]:
    header = ctypes.sizeof(ctypes.c_uint32)
    count = ctypes.c_uint32.from_buffer_copy(data).value
    row_size = ctypes.sizeof(_AddressRow)
    if count > (len(data) - header) // row_size:
        return ()
    addresses: dict[str, None] = {}
    for i in range(count):
        row = _AddressRow.from_buffer_copy(data, header + i * row_size)
        if row.kind & _UNAVAILABLE:
            continue
        address = socket.inet_ntoa(int(row.address).to_bytes(4, sys.byteorder))
        if is_private_lan(address):
            addresses[address] = None
    return tuple(addresses)
