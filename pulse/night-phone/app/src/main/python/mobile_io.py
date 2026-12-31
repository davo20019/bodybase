"""Use the Android runtime for image and cryptographic operations."""
import secrets
from java import jclass

Platform = jclass("dev.loor.night.HostPlatform")


class InvalidTag(ValueError):
    pass


class AESGCM:
    def __init__(self, key):
        if len(key) != 32:
            raise ValueError("Invalid key")
        self.key = key

    @staticmethod
    def generate_key(bit_length):
        if bit_length != 256:
            raise ValueError
        return secrets.token_bytes(32)

    def encrypt(self, nonce, data, aad):
        return bytes(Platform.transform(True, self.key, nonce, data, aad))

    def decrypt(self, nonce, data, aad):
        try:
            return bytes(Platform.transform(False, self.key, nonce, data, aad))
        except Exception as exc:
            raise InvalidTag("Cannot authenticate record") from exc
