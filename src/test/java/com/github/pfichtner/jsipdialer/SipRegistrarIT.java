package com.github.pfichtner.jsipdialer;

import static com.github.pfichtner.jsipdialer.CalleeBehavior.ACCEPT_THEN_BYE;
import static com.github.pfichtner.jsipdialer.CalleeBehavior.IGNORE;
import static com.github.pfichtner.jsipdialer.CalleeBehavior.PROVISIONAL_183;
import static com.github.pfichtner.jsipdialer.CalleeBehavior.REFUSE;
import static com.github.pfichtner.jsipdialer.CalleeBehavior.RINGING_THEN_ACCEPT;
import static com.github.pfichtner.jsipdialer.CalleeBehavior.RINGING_THEN_DECLINE;
import static com.github.pfichtner.jsipdialer.SipRegistrarIT.Timeout.timeoutOfSeconds;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.file.Path;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Tag("integration")
@Testcontainers
@ExtendWith(KamailioLogDumperExtension.class)
class SipRegistrarIT {

	private static final int KAMAILIO_PORT = 15060;
	private static final String REGISTRAR_HOST = "127.0.0.1";

	@SuppressWarnings("resource")
	@Container
	static GenericContainer<?> kamailio = new GenericContainer<>(
			new ImageFromDockerfile("kamailio-test").withDockerfile(Path.of("docker/Dockerfile").toAbsolutePath())
					.withBuildArg("CACHEBUST", Long.toString(System.nanoTime())))
			.withNetworkMode("host").waitingFor(Wait.forLogMessage(".*Listening on.*", 1));

	@Test
	void callThroughRegistrar(@RegisterCallee RegisteredCallee callee) throws Exception {
		CallService callService = createCaller("callee", timeoutOfSeconds(10));
		await().atMost(5, SECONDS).alias("call() should return quickly when callee accepts, not wait for timeout")
				.untilAsserted(() -> assertThat(callService.call()).isTrue());
	}

	@Test
	void callThroughRegistrarOverTcp(@RegisterCallee(user = "calleeTcp") RegisteredCallee callee) throws Exception {
		CallService callService = createCaller("calleeTcp", timeoutOfSeconds(10), "tcp");
		await().atMost(5, SECONDS)
				.alias("call() should return quickly when callee accepts over tcp, not wait for timeout")
				.untilAsserted(() -> assertThat(callService.call()).isTrue());
	}

	@Test
	void acceptedThenRemoteBye(@RegisterCallee(user = "callee7", behavior = ACCEPT_THEN_BYE) RegisteredCallee callee)
			throws Exception {
		CallService callService = createCaller("callee7", timeoutOfSeconds(10));
		await().atMost(5, SECONDS).alias("call() should return quickly when callee accepts, not wait for timeout")
				.untilAsserted(() -> assertThat(callService.call()).isTrue());
	}

	@Test
	void acceptedDoesNotSendCancel(@RegisterCallee(user = "calleeNoCancel") RegisteredCallee callee) throws Exception {
		CallService callService = createCaller("calleeNoCancel", timeoutOfSeconds(10));
		await().atMost(5, SECONDS).alias("call() should return quickly when callee accepts, not wait for timeout")
				.untilAsserted(() -> assertThat(callService.call()).isTrue());
		assertThat(callee.isCancelReceived()).as("Callee should NOT receive CANCEL when call was accepted").isFalse();
	}

	@Test
	void acceptedThenTimeoutHangup(@RegisterCallee(user = "callee8") RegisteredCallee callee) throws Exception {
		CallService callService = createCaller("callee8", timeoutOfSeconds(3));
		await().atMost(5, SECONDS).alias("call() should return quickly when callee accepts, not wait for timeout")
				.untilAsserted(() -> assertThat(callService.call()).isTrue());
	}

	@Test
	void calleeRefuses(@RegisterCallee(user = "callee9", behavior = REFUSE) RegisteredCallee callee) throws Exception {
		CallService callService = createCaller("callee9", timeoutOfSeconds(10));
		await().atMost(5, SECONDS).alias("call() should return quickly when callee refuses, not wait for timeout")
				.untilAsserted(() -> assertThat(callService.call()).isFalse());
	}

	@Test
	void noRouteReturnsNotFound() throws Exception {
		CallService callService = createCaller("unregistered", timeoutOfSeconds(5));
		assertThat(callService.call()).isFalse();
		assertThat(callService.getReason()).contains("Not Found");
	}

	@Test
	void timeoutNoAnswer(@RegisterCallee(user = "callee11", behavior = IGNORE) RegisteredCallee callee)
			throws Exception {
		CallService callService = createCaller("callee11", timeoutOfSeconds(3));
		assertThat(callService.call()).isFalse();
		// The "200 canceling" reply to our CANCEL shares the Call-ID but has
		// CSeq method CANCEL, not INVITE. It must not be misread as the callee
		// accepting the call — otherwise call() wrongly returns true on timeout.
		assertThat(callService.getReason()).as("Reason should not be OK (CANCEL must not be mistaken for acceptance)")
				.isNotEqualTo("OK");
	}

	@Test
	void timeoutAfterProvisional(@RegisterCallee(user = "callee12", behavior = PROVISIONAL_183) RegisteredCallee callee)
			throws Exception {
		CallService callService = createCaller("callee12", timeoutOfSeconds(3));
		assertThat(callService.call()).isFalse();
		assertThat(callService.getReason()).as("Reason should indicate CANCEL, not timeout")
				.isNotEqualTo("Request Timeout");
	}

	@Test
	void timeoutSendsCancel(@RegisterCallee(user = "calleeCancel", behavior = IGNORE) RegisteredCallee callee)
			throws Exception {
		CallService callService = createCaller("calleeCancel", timeoutOfSeconds(3));
		assertThat(callService.call()).isFalse();
		callee.awaitCancel(5, SECONDS);
		assertThat(callee.isCancelReceived()).as("Callee should have received CANCEL on timeout").isTrue();
	}

	@Test
	void ringingThenAccept(
			@RegisterCallee(user = "calleeRinging", behavior = RINGING_THEN_ACCEPT) RegisteredCallee callee)
			throws Exception {
		CallService callService = createCaller("calleeRinging", timeoutOfSeconds(10));
		await().atMost(8, SECONDS).alias("call() should return quickly after 180+200, not wait for timeout")
				.untilAsserted(() -> assertThat(callService.call()).isTrue());
	}

	@Test
	void ringingThenDecline(
			@RegisterCallee(user = "calleeRingingDecline", behavior = RINGING_THEN_DECLINE) RegisteredCallee callee)
			throws Exception {
		CallService callService = createCaller("calleeRingingDecline", timeoutOfSeconds(10));
		await().atMost(8, SECONDS).alias("call() should return quickly after 180+4xx, not wait for timeout")
				.untilAsserted(() -> assertThat(callService.call()).isFalse());
	}

	private static int freePort() throws IOException {
		try (ServerSocket s = new ServerSocket(0)) {
			s.setReuseAddress(true);
			return s.getLocalPort();
		}
	}

	static record Timeout(int timeoutSeconds) {
		static Timeout timeoutOfSeconds(int seconds) {
			return new Timeout(seconds);
		}
	}

	private CallService createCaller(String destination, Timeout timeout) throws IOException {
		return createCaller(destination, timeout, "udp");
	}

	private CallService createCaller(String destination, Timeout timeout, String transport) throws IOException {
		return new CallService(REGISTRAR_HOST, KAMAILIO_PORT, "caller", "pass", destination, null,
				timeout.timeoutSeconds(), transport, freePort());
	}

}
