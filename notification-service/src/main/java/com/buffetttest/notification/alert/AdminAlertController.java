package com.buffetttest.notification.alert;

import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import com.buffetttest.notification.ApiErrors;
import com.buffetttest.notification.RequestRejected;

/** Internal admin-alert API (decision record §30 "관리자 알림"): reached by the evaluation service only. */
@RestController
class AdminAlertController {

	private final AdminAlerts alerts;

	AdminAlertController(AdminAlerts alerts) {
		this.alerts = alerts;
	}

	@PostMapping("/v1/admin-alerts")
	ResponseEntity<Void> alert(@RequestBody Map<String, Object> body) {
		alerts.send(AdminAlerts.Alert.parse(body));
		return ResponseEntity.accepted().build();
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	ResponseEntity<Map<String, String>> unreadable(HttpMessageNotReadableException ex) {
		return ApiErrors.rejected(RequestRejected.invalidAlert("unreadable body"));
	}
}
