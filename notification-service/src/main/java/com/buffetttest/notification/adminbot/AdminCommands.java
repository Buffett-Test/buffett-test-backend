package com.buffetttest.notification.adminbot;

import java.time.Instant;

/**
 * Runs one admin-chat message (backend #50). The poller calls it only for a message from the admin chat and an
 * allowed user, after recording the update, and at most once per update: whatever happens inside, it is not called
 * again for the same update.
 */
interface AdminCommands {

	/** A text message from an allowed admin in the admin chat. */
	record Message(long updateId, long chatId, long fromId, String text, Instant sentAt) {}

	void handle(Message message);
}
