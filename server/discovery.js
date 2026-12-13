const dgram = require("node:dgram");
const net = require("node:net");
const { DISCOVERY_PORT, HOST, PORT } = require("./config");
const { localAddresses, usableIpv4 } = require("./http-util");

const REQUEST = "remote-media-control-discovery-v1";
const TYPE = "remote-media-control-discovery";
const VERSION = 1;

function discoveryPayload({ port = PORT, fingerprint, hosts = localAddresses() }) {
  if (!Number.isInteger(port) || port < 1 || port > 65535) throw new TypeError("Invalid HTTPS port.");
  if (typeof fingerprint !== "string" || !/^[0-9a-f]{64}$/i.test(fingerprint)) throw new TypeError("Invalid TLS fingerprint.");
  return {
    type: TYPE,
    version: VERSION,
    port,
    fingerprint: fingerprint.toLowerCase(),
    hosts: [...new Set(hosts.filter(usableIpv4))].slice(0, 16),
  };
}

function startDiscovery(fingerprint) {
  const socket = dgram.createSocket("udp4");
  socket.on("message", (message, remote) => {
    if (message.toString("utf8") !== REQUEST || !isPrivateIpv4(remote.address)) return;
    const response = Buffer.from(JSON.stringify(discoveryPayload({ fingerprint })));
    socket.send(response, remote.port, remote.address, (error) => {
      if (error) console.error("Could not reply to receiver discovery:", error.message);
    });
  });
  socket.bind(DISCOVERY_PORT, HOST, () => console.log(`  UDP discovery: ${DISCOVERY_PORT}`));
  return socket;
}

function isPrivateIpv4(value) {
  if (!net.isIPv4(value)) return false;
  const [a, b] = value.split(".").map(Number);
  return a === 10 || (a === 172 && b >= 16 && b <= 31) || (a === 192 && b === 168) ||
    (a === 169 && b === 254) || (a === 100 && b >= 64 && b <= 127);
}

module.exports = { REQUEST, TYPE, VERSION, discoveryPayload, isPrivateIpv4, startDiscovery };
