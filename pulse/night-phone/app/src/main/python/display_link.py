"""Dedicated one-screen grant. Never serve HTML, credentials, raw records or MCP to a TV."""
import hashlib
import http.client
import json
import re
import socket
import ssl
import time

import local_mcp
from bodyreadout import config, live, routes


class DisplayGrant(local_mcp.Grant):
    endpoint = "/display"

    def __init__(self, database):
        super().__init__([])
        self.db = database
        self.settings = config.load()
        self.expires = time.monotonic()+10800

    def rpc(self, msg):
        from contextlib import closing
        if set(msg) != {"path"} or not isinstance(msg["path"], str):
            return {"error":"Display only"}
        path = msg["path"]
        if path == "state":
            with closing(live.connect(self.db)) as db:
                return live.state(db,weight_kg=self.settings.weight_kg) | {"units":self.settings.units,"page":""}
        if re.fullmatch("routes/[a-z-]+",path) and path[7:] in routes.load():
            return routes.load()[path[7:]]
        return {"error":"Display only"}


class Screen:
    """TV client. Confirm the actual TLS fingerprint on both screens before entering a code."""
    def __init__(self, address):
        host,port = address.strip().split(":")
        self.host = local_mcp.private_ip(host)
        self.port = int(port)
        cert = ssl.get_server_certificate((self.host,self.port),timeout=5)
        self.fingerprint = hashlib.sha256(ssl.PEM_cert_to_DER_cert(cert)).hexdigest()[:24]
        self.context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        self.context.load_verify_locations(cadata=cert)
        self.token = None

    def request(self, path, body):
        conn = http.client.HTTPSConnection(self.host,self.port,context=self.context)
        with socket.create_connection((self.host,self.port),timeout=4) as raw:
            with self.context.wrap_socket(raw,server_hostname="pulse.local") as sock:
                conn.sock = sock
                headers = {"Content-Type":"application/json"}
                if self.token:
                    headers["Authorization"]="Bearer "+self.token
                conn.request("POST",path,json.dumps(body),headers)
                response = conn.getresponse()
                if response.status!=200:
                    raise ValueError("Screen disconnected")
                data = json.loads(response.read(4000000))
                if "error" in data:
                    raise ValueError("Unavailable display")
                return data

    def connect(self,code):
        self.token = self.request("/pair",{"code":code})["token"]
        self.read("state")

    def read(self,path):
        if not self.token:
            raise ValueError("Pair first")
        return self.request("/display",{"path":path})
