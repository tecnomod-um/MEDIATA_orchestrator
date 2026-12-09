package org.taniwha.util;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.JwtBuilder;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;

@Component
public class JwtTokenUtil {

    private static final String NODE_SYNC_ISSUER = "mediata-node";
    private static final String NODE_SYNC_AUDIENCE = "mediata-orchestrator";
    private static final String USER_ISSUER = "mediata-orchestrator";
    private static final String USER_AUDIENCE = "mediata-central";

    @Value("${jwt.secret}")
    private String secret;

    @Value("${jwt.expiration}")
    private long expiration;

    private SecretKey getSigningKey() {
        byte[] keyBytes = secret.getBytes(StandardCharsets.UTF_8);
        return Keys.hmacShaKeyFor(keyBytes);
    }

    public String generateToken(String subject) {
        Map<String, Object> claims = new HashMap<>();
        claims.put("token_use", "central_user");
        return doGenerateToken(claims, subject);
    }

    public String generateCleaningTransactionToken(String actor, String nodeOrigin, String transaction, String action, String bodyHash) {
        String id = java.util.UUID.fromString(transaction).toString();
        if (!java.util.Set.of("prepare", "apply", "commit", "abort", "status").contains(action)) throw new IllegalArgumentException("Invalid transaction action");
        return Jwts.builder().subject(actor).issuer("mediata-orchestrator")
                .audience().add(nodeOrigin.replaceAll("/+$", "")).and()
                .claim("token_use", "cleaning_transaction").claim("operation_path", "/api/files/clean/transactions/" + id + "/" + action)
                .claim("body_hash", bodyHash).issuedAt(new Date()).expiration(new Date(System.currentTimeMillis() + 120_000))
                .signWith(getSigningKey()).compact();
    }

    private String doGenerateToken(Map<String, Object> claims, String subject) {
        JwtBuilder builder = Jwts.builder()
                .claims(claims)
                .subject(subject)
                .issuedAt(new Date(System.currentTimeMillis()))
                .expiration(new Date(System.currentTimeMillis() + expiration * 1000));
        if ("central_user".equals(claims.get("token_use"))) {
            builder.issuer(USER_ISSUER).audience().add(USER_AUDIENCE).and();
        }
        return builder.signWith(getSigningKey()).compact();
    }

    public String getUsernameFromToken(String token) {
        return getAllClaimsFromToken(token).getSubject();
    }

    public boolean isUserAccessToken(String token) {
        try {
            Claims claims = getAllClaimsFromToken(token);
            return "central_user".equals(claims.get("token_use", String.class))
                    && USER_ISSUER.equals(claims.getIssuer())
                    && claims.getAudience() != null
                    && claims.getAudience().contains(USER_AUDIENCE)
                    && claims.getSubject() != null
                    && claims.getExpiration() != null
                    && !claims.getExpiration().before(new Date());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private Claims getAllClaimsFromToken(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public boolean validateToken(String token, String subject) {
        final String extractedSubject = getUsernameFromToken(token);
        return extractedSubject.equals(subject) && !isTokenExpired(token);
    }

    public boolean validateNodeSyncToken(String token,
                                         String nodeId,
                                         String endpoint,
                                         String publicKeyBase64) {
        try {
            if (nodeId == null || endpoint == null || publicKeyBase64 == null) {
                return false;
            }
            PublicKey publicKey = KeyFactory.getInstance("RSA").generatePublic(
                    new X509EncodedKeySpec(Base64.getDecoder().decode(publicKeyBase64)));
            Claims claims = Jwts.parser()
                    .verifyWith(publicKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();
            return "node_sync".equals(claims.get("token_use", String.class))
                    && NODE_SYNC_ISSUER.equals(claims.getIssuer())
                    && claims.getAudience() != null
                    && claims.getAudience().contains(NODE_SYNC_AUDIENCE)
                    && nodeId.equals(claims.getSubject())
                    && nodeId.equals(claims.get("node_id", String.class))
                    && endpoint.equals(claims.get("sync_endpoint", String.class))
                    && claims.getExpiration() != null
                    && !claims.getExpiration().before(new Date());
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isTokenExpired(String token) {
        final Date tokenExpiration = getAllClaimsFromToken(token).getExpiration();
        return tokenExpiration.before(new Date());
    }
}
