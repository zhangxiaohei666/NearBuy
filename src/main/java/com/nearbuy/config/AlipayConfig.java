package com.nearbuy.config;

import com.alipay.api.AlipayClient;
import com.alipay.api.DefaultAlipayClient;
import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 支付宝支付配置类
 *
 * 公钥模式（沙箱默认模式）：商户私钥签名 + 支付宝公钥验签。
 * 正式环境新应用强制证书模式时，需改用 CertAlipayClient（见落地方案文档）。
 *
 * 配置项作用速记：
 * - app-id：商户身份证号，每次请求都带着，支付宝靠它识别商户
 * - private-key：商户印章，给请求签名证明"是我发的且未被篡改"，绝不外传
 * - alipay-public-key：支付宝印章样本，回调验签的核心，防止伪造支付成功通知
 * - gateway-url：沙箱/正式网关地址，切换环境只改配置不动代码
 * - notify-url：支付宝服务器主动 POST 的异步通知地址（必须公网可达）
 * - return-url：用户支付成功后浏览器同步跳回的地址
 */
@Getter
@Configuration
public class AlipayConfig {

    private static final String FORMAT = "json";
    private static final String CHARSET = "UTF-8";

    @Value("${alipay.app-id}")
    private String appId;

    @Value("${alipay.private-key}")
    private String privateKey;

    @Value("${alipay.alipay-public-key}")
    private String alipayPublicKey;

    @Value("${alipay.gateway-url}")
    private String gatewayUrl;

    @Value("${alipay.notify-url}")
    private String notifyUrl;

    @Value("${alipay.return-url}")
    private String returnUrl;

    @Value("${alipay.sign-type:RSA2}")
    private String signType;

    /**
     * 支付宝客户端（线程安全，全局单例复用）
     * 统一下单、主动查单、退款、验签都通过它发起
     */
    @Bean
    public AlipayClient alipayClient() {
        return new DefaultAlipayClient(
                gatewayUrl, appId, privateKey,
                FORMAT, CHARSET, alipayPublicKey, signType);
    }
}
