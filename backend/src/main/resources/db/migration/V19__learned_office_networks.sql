-- Office IPs the server learned by itself (the office's public IP changes now and then).
ALTER TABLE office_networks ADD COLUMN learned BOOLEAN NOT NULL DEFAULT FALSE;

-- An unknown IP is only trusted after two different people are confirmed at the office from it.
CREATE TABLE network_sightings (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  ip VARCHAR(64) NOT NULL,
  employee_id BIGINT NOT NULL,
  seen_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
