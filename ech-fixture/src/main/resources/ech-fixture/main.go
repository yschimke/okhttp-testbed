package main

import (
	"crypto/ecdh"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	_ "embed"
	"encoding/base64"
	"encoding/binary"
	"encoding/pem"
	"fmt"
	"io"
	"log"
	"math/big"
	"net/http"
	"os"
	"strconv"
	"strings"
	"sync"
	"time"
)

// This long-lived test CA is also packaged in the Android application. CT has to run through
// Android's platform trust manager for Network Security Config policy to apply, and that manager
// can only load application trust anchors from resources known at build time.
//
//go:embed ct-fixture-ca.pem
var fixtureCAPEM []byte

// This private key is deliberately public test material and must never be used outside the local
// fixture.
//
//go:embed ct-fixture-ca-key.pem
var fixtureCAKeyPEM []byte

const (
	greenName           = "green.secret.test"
	greenPublicName     = "green.public.test"
	retryName           = "retry.secret.test"
	retryPublicName     = "retry.public.test"
	disabledName        = "disabled.secret.test"
	disabledPublicName  = "disabled.public.test"
	issue1561PublicName = "issue1561.public.test"
	ctEnforcedName      = "ct-enforced.test"
	ctOptOutName        = "ct-opt-out.test"
	dohName             = "doh.test"
)

type echKey struct {
	config    []byte
	private   []byte
	retryable bool
}

func main() {
	if len(os.Args) != 2 {
		log.Fatal("usage: fixture target|doh")
	}

	switch os.Args[1] {
	case "target":
		runTarget()
	case "doh":
		runDoH()
	default:
		log.Fatalf("unknown mode %q", os.Args[1])
	}
}

func runTarget() {
	caCert, caKey, caPEM := newCA()
	targetCertPEM, targetKeyPEM := newLeaf(
		caCert,
		caKey,
		greenName,
		greenPublicName,
		retryName,
		retryPublicName,
		disabledName,
		disabledPublicName,
		ctEnforcedName,
		ctOptOutName,
	)
	dohCertPEM, dohKeyPEM := newLeaf(caCert, caKey, dohName)
	issue1561CertPEM, issue1561KeyPEM := newLeaf(caCert, caKey, issue1561PublicName)
	targetCertificate, err := tls.X509KeyPair(targetCertPEM, targetKeyPEM)
	must(err)
	issue1561Certificate, err := tls.X509KeyPair(issue1561CertPEM, issue1561KeyPEM)
	must(err)

	greenKey := newECHKey(1, greenPublicName, true)
	retryStaleKey := newECHKey(2, retryPublicName, false)
	retryKey := newECHKey(3, retryPublicName, true)
	disabledStaleKey := newECHKey(4, disabledPublicName, false)
	disabledKey := newECHKey(5, disabledPublicName, false)
	issue1561StaleKey := newECHKey(6, issue1561PublicName, false)
	issue1561Key := newECHKey(7, issue1561PublicName, false)

	metadata := strings.Join([]string{
		"ECH_GREEN_CONFIG_LIST=" + base64.StdEncoding.EncodeToString(configList(greenKey)),
		"ECH_RETRY_STALE_CONFIG_LIST=" + base64.StdEncoding.EncodeToString(configList(retryStaleKey)),
		"ECH_DISABLED_STALE_CONFIG_LIST=" + base64.StdEncoding.EncodeToString(configList(disabledStaleKey)),
		"ECH_ISSUE1561_STALE_CONFIG_LIST=" + base64.StdEncoding.EncodeToString(configList(issue1561StaleKey)),
		"DOH_CERT=" + base64.StdEncoding.EncodeToString(dohCertPEM),
		"DOH_KEY=" + base64.StdEncoding.EncodeToString(dohKeyPEM),
		"CA_CERT=" + base64.StdEncoding.EncodeToString(caPEM),
	}, "\n") + "\n"

	go func() {
		mux := http.NewServeMux()
		mux.HandleFunc("/health", func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "ok") })
		mux.HandleFunc("/metadata", func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, metadata) })
		log.Fatal(http.ListenAndServe(":8080", mux))
	}()

	tlsConfig := &tls.Config{
		Certificates: []tls.Certificate{targetCertificate},
		MinVersion:   tls.VersionTLS13,
		GetEncryptedClientHelloKeys: func(hello *tls.ClientHelloInfo) ([]tls.EncryptedClientHelloKey, error) {
			var key echKey
			switch hello.ServerName {
			case greenPublicName:
				key = greenKey
			case retryPublicName:
				key = retryKey
			case disabledPublicName:
				key = disabledKey
			case issue1561PublicName:
				key = issue1561Key
			default:
				return []tls.EncryptedClientHelloKey{}, nil
			}
			return []tls.EncryptedClientHelloKey{{
				Config:      key.config,
				PrivateKey:  key.private,
				SendAsRetry: key.retryable,
			}}, nil
		},
		GetCertificate: func(hello *tls.ClientHelloInfo) (*tls.Certificate, error) {
			if hello.Conn != nil {
				offers.Store(hello.Conn.RemoteAddr().String(), hello.SupportedCurves)
			}
			if hello.ServerName == issue1561PublicName {
				return &issue1561Certificate, nil
			}
			return &targetCertificate, nil
		},
	}
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = fmt.Fprintf(w, `{"echAccepted":%t,"serverName":%q}`, r.TLS.ECHAccepted, r.TLS.ServerName)
	})
	// The key exchange this connection used, and the groups its ClientHello offered, for the
	// Android suite that records each platform release's defaults. Every group Go implements is
	// accepted here, X25519MLKEM768 included, so the result is the client's preference.
	mux.HandleFunc("/tls", func(w http.ResponseWriter, r *http.Request) {
		w.Header().Set("Content-Type", "application/json")
		_, _ = io.WriteString(w, namedGroupsReport(r))
	})
	server := &http.Server{Addr: ":8443", Handler: mux, TLSConfig: tlsConfig}
	log.Fatal(server.ListenAndServeTLS("", ""))
}

// The ClientHello's supported_groups, by client address, captured in GetCertificate: the
// handler only sees the finished handshake, which records the group chosen but not the offer.
var offers sync.Map

func namedGroupsReport(r *http.Request) string {
	var offered []string
	if value, ok := offers.Load(r.RemoteAddr); ok {
		for _, curve := range value.([]tls.CurveID) {
			offered = append(offered, curveName(curve))
		}
	}
	quoted := make([]string, len(offered))
	for i, name := range offered {
		quoted[i] = strconv.Quote(name)
	}
	group := ""
	if r.TLS.CurveID != 0 {
		group = curveName(r.TLS.CurveID)
	}
	return fmt.Sprintf(`{"group":%q,"helloRetryRequest":%t,"supportedCurves":[%s]}`,
		group, r.TLS.HelloRetryRequest, strings.Join(quoted, ","))
}

// Go's name for a group, or its code point for one Go doesn't name (the FFDHE groups).
func curveName(curve tls.CurveID) string {
	if name := curve.String(); !strings.HasPrefix(name, "CurveID(") {
		return name
	}
	return fmt.Sprintf("0x%04x", uint16(curve))
}

func runDoH() {
	certPEM := decodeEnvironment("DOH_CERT")
	keyPEM := decodeEnvironment("DOH_KEY")
	echConfigs := map[string][]byte{
		greenName:    decodeEnvironment("ECH_GREEN_CONFIG_LIST"),
		retryName:    decodeEnvironment("ECH_RETRY_STALE_CONFIG_LIST"),
		disabledName: decodeEnvironment("ECH_DISABLED_STALE_CONFIG_LIST"),
	}
	targetPort, err := strconv.Atoi(requiredEnvironment("TARGET_PORT"))
	must(err)
	certificate, err := tls.X509KeyPair(certPEM, keyPEM)
	must(err)

	mux := http.NewServeMux()
	mux.HandleFunc("/health", func(w http.ResponseWriter, _ *http.Request) { _, _ = io.WriteString(w, "ok") })
	mux.HandleFunc("/dns-query", func(w http.ResponseWriter, r *http.Request) {
		query, err := readDnsQuery(r)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		response, err := dnsResponse(query, echConfigs, targetPort)
		if err != nil {
			http.Error(w, err.Error(), http.StatusBadRequest)
			return
		}
		w.Header().Set("Content-Type", "application/dns-message")
		_, _ = w.Write(response)
	})
	server := &http.Server{
		Addr:    ":8053",
		Handler: mux,
		TLSConfig: &tls.Config{
			Certificates: []tls.Certificate{certificate},
			MinVersion:   tls.VersionTLS13,
		},
	}
	log.Fatal(server.ListenAndServeTLS("", ""))
}

func readDnsQuery(r *http.Request) ([]byte, error) {
	if r.Method == http.MethodPost {
		return io.ReadAll(io.LimitReader(r.Body, 65536))
	}
	if r.Method == http.MethodGet {
		encoded := r.URL.Query().Get("dns")
		return base64.RawURLEncoding.DecodeString(encoded)
	}
	return nil, fmt.Errorf("unsupported method %s", r.Method)
}

func dnsResponse(query []byte, echConfigs map[string][]byte, targetPort int) ([]byte, error) {
	if len(query) < 17 {
		return nil, fmt.Errorf("short DNS query")
	}
	questionEnd, questionName, err := dnsQuestion(query)
	if err != nil {
		return nil, err
	}
	qtype := binary.BigEndian.Uint16(query[questionEnd-4 : questionEnd-2])
	var rdata []byte
	switch qtype {
	case 1: // A
		rdata = []byte{127, 0, 0, 1}
	case 65: // HTTPS
		// A client reaching the origin on a port other than 443 asks for the HTTPS record at
		// `_<port>._https.<name>` (RFC 9460 §2.3), and the origin is on 8443. Answer that name
		// with the same record as the bare one. Without this the query fails, the client goes
		// ahead with just the A record, and the handshake carries only GREASE ECH with the
		// real name in cleartext SNI — which reads as the platform ignoring the config list.
		serviceName := stripAttrleafPort(questionName)
		if record, ok := svcParamFixture(serviceName, targetPort); ok {
			rdata = record
			break
		}
		echConfigList, ok := echConfigs[serviceName]
		if !ok {
			return nil, fmt.Errorf("no ECH fixture for %q", questionName)
		}
		rdata = httpsRecord(echConfigList, targetPort)
	case 28: // AAAA: a successful response with no answers.
	default:
	}

	answerCount := uint16(0)
	if rdata != nil {
		answerCount = 1
	}
	response := make([]byte, 12)
	copy(response[0:2], query[0:2])
	binary.BigEndian.PutUint16(response[2:4], 0x8180)
	binary.BigEndian.PutUint16(response[4:6], 1)
	binary.BigEndian.PutUint16(response[6:8], answerCount)
	response = append(response, query[12:questionEnd]...)
	if rdata == nil {
		return response, nil
	}
	response = append(response, 0xc0, 0x0c)
	response = appendUint16(response, qtype)
	response = appendUint16(response, 1)
	response = appendUint32(response, 60)
	response = appendUint16Length(response, rdata)
	return response, nil
}

func dnsQuestion(query []byte) (int, string, error) {
	position := 12
	var labels []string
	for {
		if position >= len(query) {
			return 0, "", fmt.Errorf("invalid DNS name")
		}
		length := int(query[position])
		position++
		if length == 0 {
			break
		}
		if length > 63 || position+length > len(query) {
			return 0, "", fmt.Errorf("invalid DNS label")
		}
		labels = append(labels, string(query[position:position+length]))
		position += length
	}
	if position+4 > len(query) {
		return 0, "", fmt.Errorf("short DNS question")
	}
	return position + 4, strings.ToLower(strings.Join(labels, ".")), nil
}

// Returns name without a leading `_<port>._https.` Attrleaf prefix, or name unchanged.
func stripAttrleafPort(name string) string {
	labels := strings.SplitN(name, ".", 3)
	if len(labels) < 3 || labels[1] != "_https" || len(labels[0]) < 2 || labels[0][0] != '_' {
		return name
	}
	if _, err := strconv.ParseUint(labels[0][1:], 10, 16); err != nil {
		return name
	}
	return labels[2]
}

func httpsRecord(echConfigList []byte, targetPort int) []byte {
	result := appendUint16(nil, 1) // SvcPriority.
	result = append(result, 0)     // TargetName is the owner name.
	result = appendSvcParam(result, 1, []byte{2, 'h', '2', 8, 'h', 't', 't', 'p', '/', '1', '.', '1'})
	port := make([]byte, 2)
	binary.BigEndian.PutUint16(port, uint16(targetPort))
	result = appendSvcParam(result, 3, port)
	result = appendSvcParam(result, 4, []byte{127, 0, 0, 1})
	result = appendSvcParam(result, 5, echConfigList)
	return result
}

// The SvcParams nobody publishes, published.
//
// RFC 9460 defines rather more than the web actually uses: `alpn` and the address hints are
// everywhere, and `no-default-alpn`, `mandatory` and AliasMode are close to unobtainable in the
// wild — which is exactly why a client's handling of them goes untested. These names exist to be
// asked about, and each one differs from an ordinary record in a single way.
//
// The names are under `.test`, reserved by RFC 2606, so they cannot collide with anything real.
func svcParamFixture(name string, targetPort int) ([]byte, bool) {
	port := appendUint16(nil, uint16(targetPort))

	switch name {
	// AliasMode: priority zero, and a target name instead of parameters. A client is meant to
	// follow it to the target rather than treat it as a service binding.
	case "alias.svcb.test":
		result := appendUint16(nil, 0)
		return appendDnsName(result, "green.secret.test"), true

	// The default ALPN suppressed. `alpn=h2` alone means h2 *and* http/1.1 by RFC 9460 §7.1.1;
	// with this parameter present it means h2 only, and a client that ignored it would believe an
	// origin speaks a protocol it has explicitly disclaimed.
	case "nodefaultalpn.svcb.test":
		result := appendUint16(nil, 1)
		result = append(result, 0)
		result = appendSvcParam(result, 1, []byte{2, 'h', '2'})
		result = appendSvcParam(result, 2, nil) // no-default-alpn, which carries no value
		result = appendSvcParam(result, 3, port)
		return result, true

	// `mandatory` naming a parameter the client must understand or reject the record. Here it
	// names `alpn`, which every client understands, so the record has to be *used* rather than
	// discarded — the failure this catches is a client that treats any `mandatory` as too hard.
	case "mandatory.svcb.test":
		result := appendUint16(nil, 1)
		result = append(result, 0)
		result = appendSvcParam(result, 0, appendUint16(nil, 1)) // mandatory=alpn
		result = appendSvcParam(result, 1, []byte{2, 'h', '2'})
		result = appendSvcParam(result, 3, port)
		return result, true

	// `alpn` naming a protocol the client cannot speak, and *not* naming one it can. A client with
	// no HTTP/3 has to read this without concluding the origin is unreachable, and without
	// inventing `h2` to make the list usable — issue #12's third bullet, which is a DNS question
	// rather than a handshake one.
	case "h3only.svcb.test":
		result := appendUint16(nil, 1)
		result = append(result, 0)
		result = appendSvcParam(result, 1, []byte{2, 'h', '3'})
		result = appendSvcParam(result, 3, port)
		return result, true

	// An unregistered parameter key alongside ordinary ones. The registry is designed to be
	// extended, so a client must ignore what it does not recognise rather than reject the record
	// — forward compatibility, tested the only way it can be.
	case "unknownparam.svcb.test":
		result := appendUint16(nil, 1)
		result = append(result, 0)
		result = appendSvcParam(result, 1, []byte{2, 'h', '2'})
		result = appendSvcParam(result, 3, port)
		result = appendSvcParam(result, 31337, []byte("nothing here is defined"))
		return result, true
	}
	return nil, false
}

// A DNS name in wire format: length-prefixed labels, then a zero byte.
func appendDnsName(dst []byte, name string) []byte {
	for _, label := range strings.Split(name, ".") {
		dst = append(dst, byte(len(label)))
		dst = append(dst, label...)
	}
	return append(dst, 0)
}

func appendSvcParam(dst []byte, key uint16, value []byte) []byte {
	dst = appendUint16(dst, key)
	return appendUint16Length(dst, value)
}

func marshalECHConfig(id byte, publicKey []byte, publicName string, maxNameLength byte) []byte {
	contents := []byte{id}
	contents = appendUint16(contents, 0x0020) // DHKEM(X25519, HKDF-SHA256).
	contents = appendUint16Length(contents, publicKey)
	cipherSuites := appendUint16(nil, 0x0001)         // HKDF-SHA256.
	cipherSuites = appendUint16(cipherSuites, 0x0001) // AES-128-GCM.
	contents = appendUint16Length(contents, cipherSuites)
	contents = append(contents, maxNameLength, byte(len(publicName)))
	contents = append(contents, publicName...)
	contents = appendUint16(contents, 0) // Extensions.

	config := appendUint16(nil, 0xfe0d)
	return appendUint16Length(config, contents)
}

func newECHKey(id byte, publicName string, retryable bool) echKey {
	privateKey, err := ecdh.X25519().GenerateKey(rand.Reader)
	must(err)
	return echKey{
		config:    marshalECHConfig(id, privateKey.PublicKey().Bytes(), publicName, 64),
		private:   privateKey.Bytes(),
		retryable: retryable,
	}
}

func configList(key echKey) []byte {
	return appendUint16Length(nil, key.config)
}

func appendUint16(dst []byte, value uint16) []byte {
	return binary.BigEndian.AppendUint16(dst, value)
}

func appendUint32(dst []byte, value uint32) []byte {
	return binary.BigEndian.AppendUint32(dst, value)
}

func appendUint16Length(dst, value []byte) []byte {
	dst = appendUint16(dst, uint16(len(value)))
	return append(dst, value...)
}

func newCA() (*x509.Certificate, *ecdsa.PrivateKey, []byte) {
	certificateBlock, _ := pem.Decode(fixtureCAPEM)
	if certificateBlock == nil {
		log.Fatal("invalid fixture CA certificate")
	}
	certificate, err := x509.ParseCertificate(certificateBlock.Bytes)
	must(err)
	keyBlock, _ := pem.Decode(fixtureCAKeyPEM)
	if keyBlock == nil {
		log.Fatal("invalid fixture CA private key")
	}
	parsedKey, err := x509.ParseECPrivateKey(keyBlock.Bytes)
	must(err)
	return certificate, parsedKey, fixtureCAPEM
}

func newLeaf(ca *x509.Certificate, caKey *ecdsa.PrivateKey, names ...string) ([]byte, []byte) {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	must(err)
	now := time.Now()
	template := &x509.Certificate{
		SerialNumber: big.NewInt(now.UnixNano()),
		Subject:      pkix.Name{CommonName: names[0]},
		DNSNames:     names,
		NotBefore:    now.Add(-time.Hour),
		NotAfter:     now.Add(24 * time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, template, ca, &key.PublicKey, caKey)
	must(err)
	keyDER, err := x509.MarshalPKCS8PrivateKey(key)
	must(err)
	return pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: keyDER})
}

func requiredEnvironment(name string) string {
	value := os.Getenv(name)
	if value == "" {
		log.Fatalf("%s is not set", name)
	}
	return value
}

func decodeEnvironment(name string) []byte {
	value, err := base64.StdEncoding.DecodeString(requiredEnvironment(name))
	must(err)
	return value
}

func must(err error) {
	if err != nil {
		log.Fatal(err)
	}
}
