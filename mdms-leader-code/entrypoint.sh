#!/bin/sh
# Starts as root only to copy the user's kubeconfig (readable by its owner only, whoever that is
# on the host) to a private copy for the app user, then runs the tool as that user.
set -e
if [ -f /host-kube/config ]; then
  mkdir -p /tmp/kube
  cp /host-kube/config /tmp/kube/config
  chown -R app:app /tmp/kube
  chmod 700 /tmp/kube
  chmod 600 /tmp/kube/config
fi
exec setpriv --reuid=app --regid=app --init-groups java -jar /opt/ledger/app.jar "$@"
