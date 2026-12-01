-- Additive ordered album receipts; existing first message ID remains unchanged.
ALTER TABLE jobs ADD COLUMN delivery_message_ids TEXT;
