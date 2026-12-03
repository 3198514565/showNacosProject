package com.shownacos.monitor.client;

import com.shownacos.monitor.client.dto.NacosInstanceListDTO;
import com.shownacos.monitor.client.dto.NacosLoginDTO;
import com.shownacos.monitor.client.dto.NacosServiceListDTO;
import com.shownacos.monitor.config.NacosMonitorProperties;
import com.shownacos.monitor.exception.NacosUnavailableException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.http.client.SimpleClientHttpRequestFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * 基于 Nacos 官方 OpenAPI（v1）的只读客户端，避免引入 Nacos SDK 与 Spring Cloud 依赖。
 * 相关接口：
 * - GET /nacos/v1/ns/service/list
 * - GET /nacos/v1/ns/instance/list
 * - POST /nacos/v1/auth/login（仅鉴权开启时）
 */
@Slf4j
@Component
public class NacosOpenApiClient {

    private static final String SERVICE_LIST_PATH = "/nacos/v1/ns/service/list";
    private static final String INSTANCE_LIST_PATH = "/nacos/v1/ns/instance/list";
    private static final String LOGIN_PATH = "/nacos/v1/auth/login";

    private final NacosMonitorProperties properties;
    private final RestClient restClient;

    private volatile String accessToken;
    private volatile long tokenExpireAt;

    public NacosOpenApiClient(NacosMonitorProperties properties) {
        this.properties = properties;

        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout((int) properties.getConnectTimeout().toMillis());
        requestFactory.setReadTimeout((int) properties.getReadTimeout().toMillis());

        this.restClient = RestClient.builder()
                .baseUrl(resolveBaseUrl(properties.getServerAddr()))
                .requestFactory(requestFactory)
                .build();
    }

    /**
     * 分页拉取命名空间下的全部服务名。
     */
    public List<String> listServices() {
        List<String> serviceNames = new ArrayList<>();
        int pageNo = 1;
        while (true) {
            UriComponentsBuilder uri = UriComponentsBuilder.fromPath(SERVICE_LIST_PATH)
                    .queryParam("pageNo", pageNo)
                    .queryParam("pageSize", properties.getPageSize())
                    .queryParam("groupName", properties.getGroup());
            appendCommonParams(uri);

            NacosServiceListDTO page = get(uri, NacosServiceListDTO.class, "拉取 Nacos 服务列表失败");
            if (page == null || page.getDoms() == null || page.getDoms().isEmpty()) {
                break;
            }
            serviceNames.addAll(page.getDoms());
            if (serviceNames.size() >= page.getCount()) {
                break;
            }
            pageNo++;
        }
        return serviceNames;
    }

    /**
     * 查询单个服务的全部实例。
     */
    public NacosInstanceListDTO listInstances(String serviceName) {
        UriComponentsBuilder uri = UriComponentsBuilder.fromPath(INSTANCE_LIST_PATH)
                .queryParam("serviceName", serviceName)
                .queryParam("groupName", properties.getGroup())
                .queryParam("pageNo", 1)
                .queryParam("pageSize", properties.getPageSize());
        appendCommonParams(uri);

        NacosInstanceListDTO response = get(uri, NacosInstanceListDTO.class,
                "查询服务 " + serviceName + " 的实例列表失败");
        return response == null ? new NacosInstanceListDTO() : response;
    }

    private void appendCommonParams(UriComponentsBuilder uri) {
        if (StringUtils.hasText(properties.getNamespace())) {
            uri.queryParam("namespaceId", properties.getNamespace());
        }
        String token = resolveToken();
        if (token != null) {
            uri.queryParam("accessToken", token);
        }
    }

    /**
     * 未配置用户名时直接匿名访问；配置后懒加载并缓存登录令牌。
     */
    private String resolveToken() {
        if (!StringUtils.hasText(properties.getUsername())) {
            return null;
        }
        long now = System.currentTimeMillis();
        if (accessToken != null && now < tokenExpireAt) {
            return accessToken;
        }
        synchronized (this) {
            if (accessToken == null || System.currentTimeMillis() >= tokenExpireAt) {
                login();
            }
            return accessToken;
        }
    }

    private void login() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("username", properties.getUsername());
        form.add("password", properties.getPassword());

        NacosLoginDTO result;
        try {
            result = restClient.post()
                    .uri(LOGIN_PATH)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(NacosLoginDTO.class);
        } catch (RestClientException e) {
            throw new NacosUnavailableException("Nacos 鉴权失败，请检查用户名与密码", e);
        }

        if (result == null || !StringUtils.hasText(result.getAccessToken())) {
            throw new NacosUnavailableException("Nacos 鉴权失败：未返回 accessToken");
        }

        long ttlSeconds = result.getTokenTtl() > 0 ? result.getTokenTtl() : 18000;
        this.accessToken = result.getAccessToken();
        this.tokenExpireAt = System.currentTimeMillis() + Math.max(ttlSeconds - 60, 30) * 1000L;
        log.info("Nacos 登录成功，令牌有效期 {} 秒", ttlSeconds);
    }

    private <T> T get(UriComponentsBuilder uri, Class<T> responseType, String errorMessage) {
        String url = uri.build().encode().toUriString();
        try {
            return restClient.get().uri(url).retrieve().body(responseType);
        } catch (RestClientException e) {
            throw new NacosUnavailableException(errorMessage + "：" + e.getMessage(), e);
        }
    }

    private String resolveBaseUrl(String serverAddr) {
        String address = serverAddr.endsWith("/")
                ? serverAddr.substring(0, serverAddr.length() - 1)
                : serverAddr;
        return address.startsWith("http://") || address.startsWith("https://")
                ? address
                : "http://" + address;
    }
}
