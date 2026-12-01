package com.example.eureka_server.config;


import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.netflix.eureka.server.event.EurekaInstanceCanceledEvent;
import org.springframework.cloud.netflix.eureka.server.event.EurekaInstanceRegisteredEvent;
import org.springframework.cloud.netflix.eureka.server.event.EurekaInstanceRenewedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
public class EurekaAuditLogListener {

	private static final Logger log = LoggerFactory.getLogger(EurekaAuditLogListener.class);

	@EventListener
	public void onInstanceRegistered(EurekaInstanceRegisteredEvent event) {
		log.info("Registered instance app={} instanceId={}",
				event.getInstanceInfo().getAppName(),
				event.getInstanceInfo().getInstanceId());
	}

	@EventListener
	public void onInstanceRenewed(EurekaInstanceRenewedEvent event) {
		log.debug("Renewed lease app={} instanceId={}",
				event.getAppName(),
				event.getServerId());
	}

	@EventListener
	public void onInstanceCanceled(EurekaInstanceCanceledEvent event) {
		log.warn("Canceled instance app={} serverId={}",
				event.getAppName(),
				event.getServerId());
	}
}