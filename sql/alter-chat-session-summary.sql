ALTER TABLE chat_sessions
  ADD COLUMN summary LONGTEXT NULL,
  ADD COLUMN summary_upto_sequence_no BIGINT NOT NULL DEFAULT 0;
