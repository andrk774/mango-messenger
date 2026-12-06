-- A lost claim response must return the same one-time KeyPackage to the same
-- requester, chat and target. A different enrollment operation consumes a new one.
CREATE TABLE e2ee_package_claims (
    conversation_id UUID NOT NULL REFERENCES conversations(id),
    requester_device_id UUID NOT NULL REFERENCES e2ee_devices(id),
    target_device_id UUID NOT NULL REFERENCES e2ee_devices(id),
    operation_id UUID NOT NULL,
    package_id UUID NOT NULL UNIQUE REFERENCES e2ee_key_packages(id),
    PRIMARY KEY (conversation_id, requester_device_id, target_device_id, operation_id)
);
