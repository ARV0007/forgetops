# Day 20: two random secrets for the local key vault, made once and kept in .env (never in git; only you can read it).
# Docker Compose and the app both read that file by themselves.
# Losing it while the vault's data still exists = the vault can never be opened again = everyone is forgotten.
if ! grep -q '^OPENBAO_SEAL_KEY=.' .env 2>/dev/null; then
  ( umask 077
    { [ -f .env ] && cat .env
      echo "OPENBAO_SEAL_KEY=$(openssl rand -hex 32)"
      echo "OPENBAO_SECRET_ID=$(openssl rand -hex 32)"; } > .env.new && mv .env.new .env )
fi
