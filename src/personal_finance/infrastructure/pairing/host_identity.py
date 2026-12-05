"""Постоянный TLS-ключ Windows и его защита средствами профиля Windows."""

import ctypes
import secrets
import ssl
import sys
from ctypes import wintypes
from dataclasses import dataclass, field
from datetime import UTC, datetime, timedelta
from pathlib import Path
from tempfile import TemporaryDirectory

from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.x509.oid import ExtendedKeyUsageOID, NameOID


@dataclass(frozen=True)
class HostIdentity:
    certificate: x509.Certificate
    key: ec.EllipticCurvePrivateKey = field(repr=False)

    @classmethod
    def create(cls) -> "HostIdentity":
        key = ec.generate_private_key(ec.SECP256R1())
        name = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "Crown LAN")])
        now = datetime.now(UTC)
        certificate = (
            x509.CertificateBuilder()
            .subject_name(name)
            .issuer_name(name)
            .public_key(key.public_key())
            .serial_number(x509.random_serial_number())
            .not_valid_before(now - timedelta(minutes=5))
            .not_valid_after(now + timedelta(days=3650))
            .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
            .add_extension(x509.ExtendedKeyUsage([ExtendedKeyUsageOID.SERVER_AUTH]), False)
            .sign(key, hashes.SHA256())
        )
        return cls(certificate, key)

    @classmethod
    def read(cls, bundle: bytes) -> "HostIdentity":
        certificate = x509.load_pem_x509_certificate(bundle)
        start = bundle.index(b"-----BEGIN PRIVATE KEY-----")
        key = serialization.load_pem_private_key(bundle[start:], password=None)
        if not isinstance(key, ec.EllipticCurvePrivateKey) or not isinstance(
            key.curve, ec.SECP256R1
        ):
            raise ValueError("Повреждён ключ сопряжения")
        identity = cls(certificate, key)
        public_bytes = serialization.Encoding.DER
        public_format = serialization.PublicFormat.SubjectPublicKeyInfo
        if key.public_key().public_bytes(public_bytes, public_format) != (
            certificate.public_key().public_bytes(public_bytes, public_format)
        ):
            raise ValueError("Сертификат и ключ сопряжения различаются")
        return identity

    @property
    def fingerprint(self) -> str:
        return self.certificate.fingerprint(hashes.SHA256()).hex()

    def bundle(self, encryption: serialization.KeySerializationEncryption) -> bytes:
        return self.certificate.public_bytes(serialization.Encoding.PEM) + self.key.private_bytes(
            serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, encryption
        )

    def server_context(self) -> ssl.SSLContext:
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        with TemporaryDirectory(prefix="crown-lan-") as directory:
            password = secrets.token_bytes(32)
            path = Path(directory) / "identity.pem"
            path.write_bytes(self.bundle(serialization.BestAvailableEncryption(password)))
            context.load_cert_chain(path, password=password)
        return context


class _DataBlob(ctypes.Structure):
    _fields_ = [("length", wintypes.DWORD), ("data", ctypes.c_void_p)]


def protect_user_data(data: bytes, *, decrypt: bool = False) -> bytes:
    if sys.platform != "win32" or not 1 <= len(data) <= 65536:
        raise OSError("Хранилище сопряжения требует профиль Windows")
    api = ctypes.WinDLL("crypt32.dll", winmode=0x800, use_last_error=True)
    kernel = ctypes.WinDLL("kernel32.dll", winmode=0x800)
    transform = api.CryptUnprotectData if decrypt else api.CryptProtectData
    transform.argtypes = [
        ctypes.POINTER(_DataBlob),
        ctypes.c_void_p,
        ctypes.c_void_p,
        ctypes.c_void_p,
        ctypes.c_void_p,
        wintypes.DWORD,
        ctypes.POINTER(_DataBlob),
    ]
    transform.restype = wintypes.BOOL
    release = kernel.LocalFree
    release.argtypes = [ctypes.c_void_p]
    release.restype = ctypes.c_void_p
    buffer = (ctypes.c_char * len(data)).from_buffer_copy(data)
    source = _DataBlob(len(data), ctypes.addressof(buffer))
    output = _DataBlob()
    try:
        # CRYPTPROTECT_UI_FORBIDDEN, с областью текущего пользователя.
        if not transform(ctypes.byref(source), None, None, None, None, 1, ctypes.byref(output)):
            raise ctypes.WinError(ctypes.get_last_error())
        if not output.data or not 1 <= output.length <= 65536:
            raise OSError("Повреждено хранилище сопряжения")
        return ctypes.string_at(output.data, output.length)
    finally:
        ctypes.memset(ctypes.addressof(buffer), 0, len(data))
        if output.data:
            if output.length <= 65536:
                ctypes.memset(output.data, 0, output.length)
            release(output.data)
