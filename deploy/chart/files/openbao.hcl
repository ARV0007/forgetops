# The key vault in the cluster. Like in docker-compose.yml (a test compares what the app may do), with one difference:
# there is no root token. Nobody can look behind the app's back here.
#
# seal "static": the unlocking key is a Kubernetes secret. On the server, one key in Oracle's vault can take over
# (infra/seal.tf made it). Since OpenBao 2.7 that needs the plugin "ocikms"; not switched on yet.
disable_mlock = true
api_addr      = "http://openbao.forgetops-vault:8200"
cluster_addr  = "http://openbao.forgetops-vault:8201"
listener "tcp" {
  address     = "0.0.0.0:8200"
  tls_disable = true
}
storage "raft" {
  path    = "/openbao/file"
  node_id = "forgetops-1"
}
seal "static" {
  current_key_id = "local-1"
  current_key    = "env://OPENBAO_SEAL_KEY"
}
# Every request to the vault is written down (names and results; secret values only as a keyed hash).
audit "file" "to-file" {
  options {
    file_path = "/openbao/logs/audit.log"
  }
}
initialize "forgetops" {
  request "transit" {
    operation = "update"
    path      = "sys/mounts/transit"
    data      = { type = "transit" }
  }
  request "approle" {
    operation = "update"
    path      = "sys/auth/approle"
    data      = { type = "approle" }
  }
  # What the app may do, and nothing else: people's keys and the notary's signature. It can't export a key,
  # make or restore a backup, delete the notary's key, or change the vault.
  request "policy" {
    operation = "update"
    path      = "sys/policies/acl/forgetops-app"
    data = {
      policy = <<POLICY
path "transit/keys"                       { capabilities = ["list"] }
path "transit/keys/subject-*"             { capabilities = ["create", "update", "read", "delete"] }
path "transit/datakey/plaintext/subject-*" { capabilities = ["update"] }
path "transit/decrypt/subject-*"          { capabilities = ["update"] }
path "transit/keys/forgetops-notary"      { capabilities = ["create", "update", "read"] }
path "transit/sign/forgetops-notary"      { capabilities = ["update"] }
POLICY
    }
  }
  request "role" {
    operation = "update"
    path      = "auth/approle/role/forgetops-app"
    data = {
      token_policies          = ["forgetops-app"]
      token_no_default_policy = true
      token_ttl               = "1h"
      token_max_ttl           = "1h"
    }
  }
  request "role-id" {
    operation = "update"
    path      = "auth/approle/role/forgetops-app/role-id"
    data      = { role_id = "forgetops-app" }
  }
  request "secret-id" {
    operation = "update"
    path      = "auth/approle/role/forgetops-app/custom-secret-id"
    data = {
      secret_id = {
        eval_type   = "string"
        eval_source = "env"
        env_var     = "OPENBAO_SECRET_ID"
      }
    }
  }
}
