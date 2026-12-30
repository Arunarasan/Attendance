-- When a learned office IP was last confirmed from a registered access point. Learned IPs stop counting a few days after this.
ALTER TABLE office_networks ADD COLUMN last_seen_at TIMESTAMP NULL;
UPDATE office_networks SET last_seen_at = CURRENT_TIMESTAMP WHERE learned = TRUE;
