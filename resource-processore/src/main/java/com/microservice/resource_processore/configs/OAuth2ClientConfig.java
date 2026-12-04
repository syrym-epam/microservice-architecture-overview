package com.microservice.resource_processore.configs;

import java.io.IOException;
import java.util.List;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.web.client.RestTemplate;

import com.microservice.resource_processore.util.TraceIdHttpInterceptor;

@Configuration
public class OAuth2ClientConfig {

    @Bean
    public OAuth2AuthorizedClientManager authorizedClientManager(
            ClientRegistrationRepository clientRegistrationRepository,
            OAuth2AuthorizedClientService authorizedClientService) {

        var authorizedClientProvider = OAuth2AuthorizedClientProviderBuilder.builder()
                .clientCredentials()
                .build();

        var manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(
                clientRegistrationRepository, authorizedClientService);
        manager.setAuthorizedClientProvider(authorizedClientProvider);
        return manager;
    }

    @Bean
    public ClientHttpRequestInterceptor bearerTokenInterceptor(
            OAuth2AuthorizedClientManager manager,
            @Value("${app.oauth2.client-registration-id:keycloak}") String registrationId,
            @Value("${app.oauth2.principal-name:resource-processore}") String principalName) {

        return new ClientHttpRequestInterceptor() {
            @Override
            public ClientHttpResponse intercept(
                    HttpRequest request,
                    byte[] body,
                    ClientHttpRequestExecution execution) throws IOException {

                if (!request.getHeaders().containsHeader(HttpHeaders.AUTHORIZATION)) {
                    OAuth2AuthorizeRequest authorizeRequest = OAuth2AuthorizeRequest
                            .withClientRegistrationId(registrationId)
                            .principal(principalName)
                            .build();

                    OAuth2AuthorizedClient client = manager.authorize(authorizeRequest);
                    if (client == null || client.getAccessToken() == null) {
                        throw new IllegalStateException(
                                "Failed to authorize OAuth2 client registration: " + registrationId);
                    }
                    request.getHeaders().setBearerAuth(client.getAccessToken().getTokenValue());
                }
                return execution.execute(request, body);
            }
        };
    }

    @Bean
    public RestTemplate oauthRestTemplate(
            @Qualifier("bearerTokenInterceptor") ClientHttpRequestInterceptor bearerTokenInterceptor,
            TraceIdHttpInterceptor traceIdHttpInterceptor) {

        RestTemplate restTemplate = new RestTemplate();
        restTemplate.setInterceptors(List.of(bearerTokenInterceptor, traceIdHttpInterceptor));
        return restTemplate;
    }
}