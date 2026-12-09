//! TLS for PostgreSQL connections, as libpq's `sslmode` reads the Encryption choice:
//! Prefer and Require encrypt without checking the certificate, Verify certificate
//! checks it against the Mozilla roots and the host name (`verify-full`).

use std::sync::Arc;

use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::crypto::WebPkiSupportedAlgorithms;
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{ClientConfig, DigitallySignedStruct, RootCertStore, SignatureScheme};
use tokio_postgres_rustls::MakeRustlsConnect;

use crate::connection::Encryption;
use crate::driver::{DriverError, Result};

pub(crate) type Tls = MakeRustlsConnect;

/// The connector for `encryption`, on the crypto provider MySQL and Redis use.
pub(crate) fn new(encryption: Encryption) -> Result<Tls> {
    if encryption == Encryption::VerifyCertificate {
        return verifying(RootCertStore {
            roots: webpki_roots::TLS_SERVER_ROOTS.to_vec(),
        });
    }
    let provider = Arc::new(rustls::crypto::aws_lc_rs::default_provider());
    let config = ClientConfig::builder_with_provider(Arc::clone(&provider))
        .with_safe_default_protocol_versions()
        .map_err(|e| DriverError::Invalid(format!("TLS setup: {e}")))?
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(AnyCertificate(
            provider.signature_verification_algorithms,
        )))
        .with_no_client_auth();
    Ok(MakeRustlsConnect::new(config))
}

/// A connector that checks the certificate against `roots` and the host name. The
/// tests pass their own CA here; users get the Mozilla roots.
pub(crate) fn verifying(roots: RootCertStore) -> Result<Tls> {
    let config = ClientConfig::builder_with_provider(Arc::new(
        rustls::crypto::aws_lc_rs::default_provider(),
    ))
    .with_safe_default_protocol_versions()
    .map_err(|e| DriverError::Invalid(format!("TLS setup: {e}")))?
    .with_root_certificates(roots)
    .with_no_client_auth();
    Ok(MakeRustlsConnect::new(config))
}

/// Why Verify certificate refused the server's certificate, in words, when that is
/// what `e` is: `None` for any other error.
pub(crate) fn refusal(e: &tokio_postgres::Error, host: &str) -> Option<String> {
    let mut source = std::error::Error::source(e);
    while let Some(c) = source {
        if let Some(rustls::Error::InvalidCertificate(cert)) = c.downcast_ref::<rustls::Error>() {
            return Some(certificate_text(cert, host));
        }
        // tokio-postgres-rustls hands the handshake's error over as an io::Error.
        if let Some(rustls::Error::InvalidCertificate(cert)) = c
            .downcast_ref::<std::io::Error>()
            .and_then(|io| io.get_ref())
            .and_then(|inner| inner.downcast_ref::<rustls::Error>())
        {
            return Some(certificate_text(cert, host));
        }
        source = c.source();
    }
    None
}

fn certificate_text(cert: &rustls::CertificateError, host: &str) -> String {
    use rustls::CertificateError as C;
    let why = match cert {
        C::UnknownIssuer => "is not signed by a trusted certificate authority (Verify \
             certificate trusts the public authorities in Mozilla's list)"
            .to_owned(),
        C::NotValidForName | C::NotValidForNameContext { .. } => {
            format!("is not valid for the host name {host}")
        }
        C::Expired | C::ExpiredContext { .. } => "has expired".to_owned(),
        C::NotValidYet | C::NotValidYetContext { .. } => "is not valid yet".to_owned(),
        C::Revoked => "has been revoked".to_owned(),
        other => format!("was refused ({other:?})"),
    };
    format!(
        "Verify certificate: the server's certificate {why}. Require encrypts the \
         connection without checking the certificate."
    )
}

/// Accepts any certificate (`sslmode=require`), while still checking that the
/// handshake is signed by it.
#[derive(Debug)]
struct AnyCertificate(WebPkiSupportedAlgorithms);

impl ServerCertVerifier for AnyCertificate {
    fn verify_server_cert(
        &self,
        _end_entity: &CertificateDer<'_>,
        _intermediates: &[CertificateDer<'_>],
        _server_name: &ServerName<'_>,
        _ocsp_response: &[u8],
        _now: UnixTime,
    ) -> std::result::Result<ServerCertVerified, rustls::Error> {
        Ok(ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(message, cert, dss, &self.0)
    }

    fn verify_tls13_signature(
        &self,
        message: &[u8],
        cert: &CertificateDer<'_>,
        dss: &DigitallySignedStruct,
    ) -> std::result::Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(message, cert, dss, &self.0)
    }

    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.0.supported_schemes()
    }
}
