
#!/usr/bin/env bash

set -euo pipefail

KUBECONFIG="/etc/rancher/k3s/k3s.yaml"
ARGO_NAMESPACE="argocd"
ARGO_RELEASE="argocd"
ARGO_REPO="https://argoproj.github.io/argo-helm"

echo "======================================"
echo " Installing K3s + Helm + Argo CD"
echo "======================================"

# Check Debian
if [[ ! -f /etc/debian_version ]]; then
    echo "Error: This script requires Debian."
    exit 1
fi

# Check root privileges
if [[ "$EUID" -ne 0 ]]; then
    echo "Please run with sudo: sudo $0"
    exit 1
fi

# 1. Update system packages
echo "[1/5] Updating Debian packages..."

apt-get update
apt-get upgrade -y

apt-get install -y \
    curl \
    ca-certificates \
    iptables

# 2. Install K3s
echo "[2/5] Installing K3s..."

if ! command -v k3s &>/dev/null; then
    curl -sfL https://get.k3s.io | sh -
else
    echo "K3s is already installed. Skipping."
fi

# Wait for K3s API
echo "Waiting for K3s API..."

export KUBECONFIG

for i in {1..60}; do
    if k3s kubectl get nodes &>/dev/null; then
        break
    fi

    if [[ "$i" -eq 60 ]]; then
        echo "Error: K3s API did not become ready."
        exit 1
    fi

    sleep 5
done

# 3. Install Helm 3
echo "[3/5] Installing Helm..."

if ! command -v helm &>/dev/null; then
    HELM_INSTALLER="$(mktemp)"

    curl -fsSL \
        https://raw.githubusercontent.com/helm/helm/main/scripts/get-helm-3 \
        -o "$HELM_INSTALLER"

    chmod 700 "$HELM_INSTALLER"
    "$HELM_INSTALLER"

    rm -f "$HELM_INSTALLER"
else
    echo "Helm is already installed. Skipping."
fi

helm version

# 4. Configure Argo CD Helm repository
echo "[4/5] Configuring Argo CD repository..."

helm repo add argo "$ARGO_REPO" --force-update
helm repo update

# 5. Install Argo CD
echo "[5/5] Installing Argo CD..."

helm upgrade --install "$ARGO_RELEASE" argo/argo-cd \
    --namespace "$ARGO_NAMESPACE" \
    --create-namespace \
    --wait \
    --timeout 10m

echo ""
echo "======================================"
echo " Installation completed!"
echo "======================================"

echo ""
echo "K3s nodes:"
kubectl get nodes

echo ""
echo "Argo CD pods:"
kubectl get pods -n "$ARGO_NAMESPACE"

echo ""
echo "Argo CD installation status:"
helm status "$ARGO_RELEASE" -n "$ARGO_NAMESPACE"

echo ""
echo "To access Argo CD UI:"
echo "kubectl port-forward svc/argocd-server 8080:443 -n argocd"

echo ""
echo "Initial admin password:"
echo "kubectl get secret argocd-initial-admin-secret \\"
echo "  -n argocd -o jsonpath='{.data.password}' | base64 -d"
