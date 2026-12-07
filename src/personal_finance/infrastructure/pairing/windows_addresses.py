"""Перечень адресов из IP Helper Windows без DNS и сетевых запросов."""

from __future__ import annotations

import ctypes
import socket
import sys
from dataclasses import dataclass

from personal_finance.infrastructure.pairing.protocol import is_private_lan

_NO_ERROR = 0
_ERROR_INSUFFICIENT_BUFFER = 122
_UNAVAILABLE = 0x0008 | 0x0040 | 0x0080
_ETHERNET = 6
_WIFI = 71
_HARDWARE = 0x01
_FILTER_OR_ENDPOINT = 0x02 | 0x80
_IF_OPER_UP = 1
_IP_UNICAST_IF = 31


@dataclass(frozen=True)
class WindowsLanAddress:
    address: str
    interface_index: int
    label: str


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


class _InterfaceRow(ctypes.Structure):
    """MIB_IF_ROW2 из netioapi.h. Имена, GUID и счётчики занимают места в ABI."""

    _fields_ = [
        ("luid", ctypes.c_uint64),
        ("index", ctypes.c_uint32),
        ("guid", ctypes.c_uint32 * 4),
        ("alias", ctypes.c_wchar * 257),
        ("description", ctypes.c_wchar * 257),
        ("physical_address_length", ctypes.c_uint32),
        ("physical_address", ctypes.c_ubyte * 32),
        ("permanent_address", ctypes.c_ubyte * 32),
        ("mtu", ctypes.c_uint32),
        ("kind", ctypes.c_uint32),
        ("tunnel", ctypes.c_uint32),
        ("media", ctypes.c_uint32),
        ("physical_medium", ctypes.c_uint32),
        ("access", ctypes.c_uint32),
        ("direction", ctypes.c_uint32),
        ("flags", ctypes.c_ubyte),
        ("oper_status", ctypes.c_uint32),
        ("admin_status", ctypes.c_uint32),
        ("media_status", ctypes.c_uint32),
        ("network_guid", ctypes.c_uint32 * 4),
        ("connection_type", ctypes.c_uint32),
        ("counters", ctypes.c_uint64 * 20),
    ]


def private_windows_addresses() -> tuple[str, ...]:
    return tuple(entry.address for entry in windows_lan_addresses())


def windows_lan_addresses() -> tuple[WindowsLanAddress, ...]:
    if sys.platform != "win32":
        return ()
    try:
        ip_helper = ctypes.WinDLL("iphlpapi.dll", winmode=0x800)
    except OSError:
        return ()
    get_entry = ip_helper.GetIfEntry2
    get_entry.argtypes = [ctypes.POINTER(_InterfaceRow)]
    get_entry.restype = ctypes.c_uint32
    interfaces: dict[int, _InterfaceRow] = {}
    physical: list[WindowsLanAddress] = []
    virtual: list[WindowsLanAddress] = []
    for address, index in _address_table(ip_helper):
        if index not in interfaces:
            row = _InterfaceRow(index=index)
            if get_entry(ctypes.byref(row)) != _NO_ERROR:
                continue
            interfaces[index] = row
        row = interfaces[index]
        if (
            row.kind not in (_ETHERNET, _WIFI)
            or row.tunnel
            or row.oper_status != _IF_OPER_UP
            or row.flags & _FILTER_OR_ENDPOINT
        ):
            continue
        if row.flags & _HARDWARE:
            label = "Wi‑Fi" if row.kind == _WIFI else "Ethernet"
            physical.append(WindowsLanAddress(address, index, label))
        else:
            virtual.append(WindowsLanAddress(address, index, "Виртуальная локальная сеть"))
    return tuple(physical or virtual)


def pin_ipv4_interface(channel: socket.socket, index: int) -> None:
    channel.setsockopt(socket.IPPROTO_IP, _IP_UNICAST_IF, index.to_bytes(4, "big"))


def _address_table(ip_helper: ctypes.WinDLL) -> tuple[tuple[str, int], ...]:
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
            return _address_rows(data.raw)
        if status != _ERROR_INSUFFICIENT_BUFFER:
            break
    return ()


def _address_rows(data: bytes) -> tuple[tuple[str, int], ...]:
    header = ctypes.sizeof(ctypes.c_uint32)
    count = ctypes.c_uint32.from_buffer_copy(data).value
    row_size = ctypes.sizeof(_AddressRow)
    if count > (len(data) - header) // row_size:
        return ()
    addresses: dict[tuple[str, int], None] = {}
    for i in range(count):
        row = _AddressRow.from_buffer_copy(data, header + i * row_size)
        if row.kind & _UNAVAILABLE:
            continue
        address = socket.inet_ntoa(int(row.address).to_bytes(4, sys.byteorder))
        if is_private_lan(address):
            addresses[address, int(row.index)] = None
    return tuple(addresses)
