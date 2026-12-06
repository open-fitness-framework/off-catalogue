#!/bin/sh
# deploy/test-tls.sh: throwaway TLS material for the report ingest E2E tests (PROJ-7).
# Generates a test CA and a TLS key + certificate for the test issuer host with the JDK's keytool,
# every time the test environment starts. Nothing here is ever committed: the output directory is
# outside the repository. The CA's own key is deleted once it has signed the issuer certificate.
#
#   ca.pem       the test CA certificate (OFC_FETCH_CA_FILE of the OFC under test)
#   issuer.p12   the issuer host's key and certificate chain, for the HTTPS server of the tests
#
# Usage: test-tls.sh <output-dir>   (TEST_TLS_HOSTS: comma-separated DNS names of the issuer host)
set -eu

out="${1:-/tls}"
hosts="${TEST_TLS_HOSTS:-host.docker.internal,localhost}"
# A recognisable TEST-ONLY password of a throwaway key store, not a secret
pass="test-only-tls"

mkdir -p "$out"
rm -f "$out/ca.p12" "$out/ca.pem" "$out/issuer.p12" "$out/issuer.csr" "$out/issuer.pem"

san=""
for host in $(echo "$hosts" | tr ',' ' '); do
  san="${san:+$san,}dns:$host"
done
first="${hosts%%,*}"

keytool -genkeypair -alias ca -keyalg EC -groupname secp256r1 -dname "CN=OFC E2E test CA" \
  -ext bc:c -validity 2 -storetype PKCS12 -keystore "$out/ca.p12" -storepass "$pass" -keypass "$pass"
keytool -exportcert -rfc -alias ca -keystore "$out/ca.p12" -storepass "$pass" -file "$out/ca.pem"

keytool -genkeypair -alias issuer -keyalg EC -groupname secp256r1 -dname "CN=$first" \
  -validity 2 -storetype PKCS12 -keystore "$out/issuer.p12" -storepass "$pass" -keypass "$pass"
keytool -certreq -alias issuer -keystore "$out/issuer.p12" -storepass "$pass" -file "$out/issuer.csr"
keytool -gencert -alias ca -keystore "$out/ca.p12" -storepass "$pass" -infile "$out/issuer.csr" \
  -outfile "$out/issuer.pem" -rfc -validity 2 -ext "san=$san" -ext ku:c=digitalSignature \
  -ext eku=serverAuth
keytool -importcert -noprompt -alias ca -file "$out/ca.pem" -keystore "$out/issuer.p12" \
  -storepass "$pass"
keytool -importcert -alias issuer -file "$out/issuer.pem" -keystore "$out/issuer.p12" \
  -storepass "$pass"

rm -f "$out/ca.p12" "$out/issuer.csr" "$out/issuer.pem"
chmod 0644 "$out/ca.pem" "$out/issuer.p12"
echo "test-tls: CA and issuer certificate for $hosts written"
