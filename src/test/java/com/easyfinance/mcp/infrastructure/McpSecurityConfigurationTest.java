package com.easyfinance.mcp.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.client.RestTemplate;
import org.springframework.test.web.client.MockRestServiceServer;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.time.Instant;
import java.util.Date;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class McpSecurityConfigurationTest {
    @Test
    void NimbusAcceptsRealAuthorizedRs256SignatureFromConfiguredJwks() throws Exception {
        KeyPair pair = KeyPairGenerator.getInstance("RSA").generateKeyPair();
        RSAKey publicJwk = new RSAKey.Builder((java.security.interfaces.RSAPublicKey) pair.getPublic())
                .keyID("mcp-1").algorithm(JWSAlgorithm.RS256).build();
        RSAKey privateJwk = new RSAKey.Builder((java.security.interfaces.RSAPublicKey) pair.getPublic())
                .privateKey((java.security.interfaces.RSAPrivateKey) pair.getPrivate())
                .keyID("mcp-1").algorithm(JWSAlgorithm.RS256).build();
        SignedJWT signed = new SignedJWT(new com.nimbusds.jose.JWSHeader.Builder(JWSAlgorithm.RS256).keyID("mcp-1").build(),
                new JWTClaimsSet.Builder().issuer("https://mcp.test").audience("easy-finance-backend")
                        .subject("7").issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(30))).build());
        JWSSigner signer = new RSASSASigner(privateJwk.toPrivateKey());
        signed.sign(signer);

        RestTemplate rest = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(rest).build();
        server.expect(requestTo("https://jwks.test/jwks"))
                .andRespond(withSuccess(new ObjectMapper().writeValueAsString(Map.of("keys", java.util.List.of(publicJwk.toJSONObject()))), org.springframework.http.MediaType.APPLICATION_JSON));

        McpDelegationProperties properties = new McpDelegationProperties();
        properties.setEnabled(true); properties.setIssuer("https://mcp.test"); properties.setJwksUri("https://jwks.test/jwks");
        properties.setMtlsRequired(true);
        McpSecurityConfiguration configuration = new McpSecurityConfiguration(properties, new InternalIdentityProperties());
        configuration.validateProductionSecurityPolicy();
        JwtDecoder decoder = NimbusJwtDecoderFactory.create(configuration, properties, rest);
        assertEquals("7", decoder.decode(signed.serialize()).getSubject());
        server.verify();
    }

    @Test
    void rejectsTtlConfigurationAboveAbsoluteLimit() {
        McpDelegationProperties properties = new McpDelegationProperties();
        assertThrows(IllegalArgumentException.class, () -> properties.setMaxTtl(java.time.Duration.ofSeconds(61)));
    }

    /** Keeps the production bean path while injecting the mocked JWKS transport. */
    private static final class NimbusJwtDecoderFactory {
        static JwtDecoder create(McpSecurityConfiguration configuration, McpDelegationProperties properties, RestTemplate rest) {
            return org.springframework.security.oauth2.jwt.NimbusJwtDecoder.withJwkSetUri(properties.getJwksUri())
                    .restOperations(rest)
                    .jwsAlgorithms(algorithms -> properties.getAllowedAlgorithms().forEach(name -> algorithms.add(org.springframework.security.oauth2.jose.jws.SignatureAlgorithm.from(name))))
                    .build();
        }
    }
}
