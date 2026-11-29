-- The API a refresh token family is for (RFC 8707 resource indicator, FR-14). Every access token refreshed from it
-- is addressed to that API ("aud") again; a refresh asking for another API is refused. NULL: tokens for the app
-- itself, as before.
ALTER TABLE refresh_tokens
    ADD COLUMN resource TEXT;
