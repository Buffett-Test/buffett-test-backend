-- /quote posts a random daily quote after the same two-step confirmation; its target is the whole post that was shown.
-- Only the list of commands a code may hold grows, as in V4.
ALTER TABLE admin_confirmation DROP CONSTRAINT admin_confirmation_command_check;
ALTER TABLE admin_confirmation ADD CONSTRAINT admin_confirmation_command_check
    CHECK (command IN ('RECOVER', 'RESEND', 'REVOKE', 'EVALUATE', 'PUBLISH', 'QUOTE'));
