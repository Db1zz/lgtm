#!/usr/bin/env bash

set -euo pipefail

KUBECONFIG="/etc/rancher/k3s/k3s.yaml"

ARGO_NAMESPACE="argocd"
ARGO_RELEASE="argocd"
ARGO_REPO="https://argoproj.github.io/argo-helm"

CSI_NAMESPACE="kube-system"
CSI_RELEASE="csi-secrets-store"
CSI_REPO="https://kubernetes-sigs.github.io/secrets-store-csi-driver/charts"

echo "======================================"
echo " Installing K3s + Helm + CSI Driver + Argo CD"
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
echo "[1/6] Updating Debian packages..."

apt-get update
apt-get upgrade -y

apt-get install -y \
    curl \
    ca-certificates \
    iptables

# 2. Install K3s
echo "[2/6] Installing K3s..."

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
echo "[3/6] Installing Helm..."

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

# 4. Install Secrets Store CSI Driver
echo "[4/6] Installing Secrets Store CSI Driver..."

helm repo add secrets-store-csi-driver "$CSI_REPO" --force-update
helm repo update

helm upgrade --install "$CSI_RELEASE" \
    secrets-store-csi-driver/secrets-store-csi-driver \
    --namespace "$CSI_NAMESPACE" \
    --create-namespace \
    --wait

# 5. Configure Argo CD Helm repository
echo "[5/6] Configuring Argo CD repository..."

helm repo add argo "$ARGO_REPO" --force-update
helm repo update

# 6. Install Argo CD
echo "[6/6] Installing Argo CD..."

helm upgrade --install "$ARGO_RELEASE" argo/argo-cd \
    --namespace "$ARGO_NAMESPACE" \
    --create-namespace \
    --wait

echo ""
echo "======================================"
echo " Installation completed!"
echo "======================================"

echo ""
echo "K3s nodes:"
kubectl get nodes

echo ""
echo "Secrets Store CSI Driver pods:"
kubectl get pods -n "$CSI_NAMESPACE" -l app=secrets-store-csi-driver

echo ""
echo "Argo CD pods:"
kubectl get pods -n "$ARGO_NAMESPACE"

echo ""
echo "Argo CD installation status:"
helm status "$ARGO_RELEASE" -n "$ARGO_NAMESPACE"

echo ""
echo "Secrets Store CSI Driver status:"
helm status "$CSI_RELEASE" -n "$CSI_NAMESPACE"

echo ""
echo "To access Argo CD UI:"
echo "kubectl port-forward svc/argocd-server 8080:443 -n argocd"

echo ""
echo "Initial admin password:"
echo "kubectl get secret argocd-initial-admin-secret \\"
echo "  -n argocd -o jsonpath='{.data.password}' | base64 -d"