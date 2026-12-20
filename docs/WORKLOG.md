# Worklog

## 2026-12-20 (Day 1)
- Chose the idea: ForgetOps, provable right-to-erasure for AI systems (free stack, 25 days).
- Created the project at ~/Documents/Coding/forgetops.
- Implemented crypto-shredding with OpenBao Transit + AES-GCM envelope encryption.
- Unit tests: EnvelopeCipherTest, InMemoryKeyVaultTest, CryptoShreddingFlowTest (Priya shredded, Rahul untouched).
- End-to-end check script: scripts/day01-verify.command.
- Next (Day 2): data passports and the "where does Priya live?" lineage query.
- Verified on the Mac: 15/15 tests, full crypto-shredding demo, STATUS: VERIFIED (commit 71f105a).
- Renamed the project to ForgetOps (codename Vismriti) and re-verified.
