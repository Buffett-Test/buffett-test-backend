-- /evaluate and /publish (backend #57) run the manual weekly run after the same two-step confirmation as /recover,
-- /resend and /revoke; their target is the Sunday. Only the list of commands a code may hold grows: existing codes and
-- every other rule stay as V3 made them.
ALTER TABLE admin_confirmation DROP CONSTRAINT admin_confirmation_command_check;
ALTER TABLE admin_confirmation ADD CONSTRAINT admin_confirmation_command_check
    CHECK (command IN ('RECOVER', 'RESEND', 'REVOKE', 'EVALUATE', 'PUBLISH'));
