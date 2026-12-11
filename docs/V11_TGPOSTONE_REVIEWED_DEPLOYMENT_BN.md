# Reviewed disabled deployment
Successful upload run 48776740991 (70/70 tests), exact version receipt:
```json
{
  "admin": {
    "activeVersion": "e73c29d2-d9c4-4f17-92e5-59fce25824b6",
    "uploadedVersion": "c50b8e85-f557-4d15-9cfc-93f8e670f06b"
  },
  "customer": {
    "activeVersion": "df9fc325-684a-4517-87b9-47703a459af2",
    "uploadedVersion": "28c25417-d90d-4480-be56-8caad3396c22"
  }
}
```
Reuse existing protected deployment/v11-tgpostone-runtime-versions branch and commercial-workers environment. Replace upload workflow trigger with reviewed deployment, not another upload. Owner approval required. Validate both baseline and candidate version bindings, exact IDs, domains, previews, secret metadata, D1 migration and nine empty tables before deployment. Deploy only existing disabled versions using percentage strategy 100, no force. Recheck both roles and D1 after. No new key, data writes, route changes, signing or APK changes. Active version IDs intentionally change; both enabled flags remain false. Previous versions retained as rollback references; no automatic rollback or forced rerun after partial failure. Stop on drift; no concurrent dashboard edits. API pre/post checks cannot exclude concurrent changes between requests. Live signer proof, HMAC equality, runtime rate-limit enforcement, non-owner denial and Android acceptance still pending. Three new tests require CI execution. API reference https://developers.cloudflare.com/api/workers/deployments/methods/create/
