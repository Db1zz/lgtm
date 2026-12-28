
#!/usr/bin/env bash

set -euo pipefail

echo "======================================"
echo " Installing K3s"
echo "======================================"

# Check Debian
if [[ ! -f /etc/debian_version ]]; then
    echo "Error: This script requires Debian."
    exit 1
fi

# Check root privileges
if [[ "$EUID" -ne 0 ]]; then
    echo "Please run with sudo:"
    echo "sudo $0"
    exit 1
fi

# Update system packages
echo "[1/4] Updating system packages..."

apt-get update
apt-get upgrade -y

# Install prerequisites
echo "[2/4] Installing prerequisites..."

apt-get install -y \
    curl \
    ca-certificates \
    iptables \
	git

# Install K3s
echo "[3/4] Installing K3s..."

curl -sfL https://get.k3s.io | sh -

# Verify installation
echo "[4/4] Verifying installation..."

systemctl enable k3s
systemctl is-active --quiet k3s || systemctl status k3s --no-pager

echo ""
echo "======================================"
echo " K3s installation completed!"
echo "======================================"

k3s --version
kubectl get nodes
kubectl get pods -A
