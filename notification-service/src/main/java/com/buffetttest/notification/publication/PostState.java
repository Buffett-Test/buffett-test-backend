package com.buffetttest.notification.publication;

import com.buffetttest.notification.telegram.TelegramFailure;

/** The recorded state of a post: a first post starts ACCEPTED, an admin resend starts SENDING. */
enum PostState {

	ACCEPTED, SENDING, POSTED, FAILED, UNKNOWN;

	static PostState of(TelegramFailure failure) {
		return failure.mayBePosted() ? UNKNOWN : FAILED;
	}

	/** The state the API answers: a resend being sent reads as a post in progress. */
	String answered() {
		return (this == SENDING ? ACCEPTED : this).name();
	}
}
