package com.buffetttest.evaluation.run;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.Properties;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * The Sunday run holds a scheduler thread while it polls Processor jobs until Tuesday 09:00 KST at the latest.
 * Another scheduled task, such as the Monday 09:00 publication, must still run in the meantime.
 */
class SchedulerPoolTest {

	@Test
	void aSecondScheduledTaskRunsWhileTheWeeklyRunIsStillWaiting() throws InterruptedException {
		var yaml = new YamlPropertiesFactoryBean();
		yaml.setResources(new ClassPathResource("application.yml"));
		Properties settings = yaml.getObject();
		String poolSize = settings.getProperty("spring.task.scheduling.pool.size", "1");

		new ApplicationContextRunner()
				.withConfiguration(AutoConfigurations.of(TaskSchedulingAutoConfiguration.class))
				.withUserConfiguration(Scheduling.class)
				.withPropertyValues("spring.task.scheduling.pool.size=" + poolSize)
				.run(context -> {
					TaskScheduler scheduler = context.getBean(TaskScheduler.class);
					var weeklyRunHolding = new CountDownLatch(1);
					var releaseWeeklyRun = new CountDownLatch(1);
					var publicationRan = new CountDownLatch(1);
					scheduler.schedule(() -> {
						weeklyRunHolding.countDown();
						try {
							releaseWeeklyRun.await(10, TimeUnit.SECONDS);
						} catch (InterruptedException ex) {
							Thread.currentThread().interrupt();
						}
					}, Instant.now());
					assertTrue(weeklyRunHolding.await(5, TimeUnit.SECONDS));
					scheduler.schedule(publicationRan::countDown, Instant.now());
					try {
						assertTrue(publicationRan.await(3, TimeUnit.SECONDS),
								"a second scheduled task must not wait for the weekly run (pool.size=" + poolSize + ")");
					} finally {
						releaseWeeklyRun.countDown();
					}
				});
	}

	@Configuration(proxyBeanMethods = false)
	@EnableScheduling
	static class Scheduling {}
}
