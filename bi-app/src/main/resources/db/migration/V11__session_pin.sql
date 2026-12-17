-- Pinned conversations are listed first in the user's history.
ALTER TABLE chat_session ADD COLUMN pinned BOOLEAN DEFAULT FALSE NOT NULL;
