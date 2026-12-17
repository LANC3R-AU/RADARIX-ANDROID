ui = false
disable_mlock = true
storage "file" {
  path = "/openbao/file"
}
listener "tcp" {
  address = "0.0.0.0:8200"
  tls_cert_file = "/run/secrets/bao.crt"
  tls_key_file = "/run/secrets/bao.key"
}
