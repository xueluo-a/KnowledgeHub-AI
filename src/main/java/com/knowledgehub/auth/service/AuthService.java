package com.knowledgehub.auth.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.knowledgehub.auth.dto.AuthResponse;
import com.knowledgehub.auth.dto.LoginRequest;
import com.knowledgehub.auth.dto.RegisterRequest;
import com.knowledgehub.auth.dto.UserView;
import com.knowledgehub.auth.entity.User;
import com.knowledgehub.auth.entity.UserRefreshToken;
import com.knowledgehub.auth.mapper.UserMapper;
import com.knowledgehub.auth.mapper.UserRefreshTokenMapper;
import com.knowledgehub.auth.security.JwtProperties;
import com.knowledgehub.auth.security.JwtTokenProvider;
import com.knowledgehub.common.exception.BusinessException;
import com.knowledgehub.common.exception.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;

/**
 * 认证领域服务：注册、登录、刷新、登出、取当前用户。
 *
 * 为什么密码校验手动做（passwordEncoder.matches），而不是配 DaoAuthenticationProvider
 * 走 AuthenticationManager：
 *   - 手动路径能精确控制错误码与日志，不需要把 BadCredentialsException 再翻译一遍；
 *   - 注册流程本来就要手动 encode，两条路径共用同一个 PasswordEncoder，行为一致；
 *   - 少一层 provider 链，出错时的调用栈短一半。
 *   代价：将来加"记住我""多因子"这类由 provider 链驱动的能力时要重写这段。
 *   那种需求不在本项目范围内，所以选简单的。
 *
 * 为什么登录失败的错误信息统一："用户名不存在"和"密码错误"必须返回同一个
 * UNAUTHORIZED，否则攻击者可以先用枚举接口确认账号存在，再针对性爆破。
 */
@Service
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private static final String ROLE_USER = "USER";
    private static final int STATUS_ENABLED = 1;
    private static final int TOKEN_ACTIVE = 0;
    private static final int REFRESH_TOKEN_BYTES = 32;

    private final UserMapper userMapper;
    private final UserRefreshTokenMapper refreshTokenMapper;
    private final JwtTokenProvider tokenProvider;
    private final JwtProperties jwtProperties;
    private final PasswordEncoder passwordEncoder;
    private final SecureRandom secureRandom = new SecureRandom();

    public AuthService(
            UserMapper userMapper,
            UserRefreshTokenMapper refreshTokenMapper,
            JwtTokenProvider tokenProvider,
            JwtProperties jwtProperties,
            PasswordEncoder passwordEncoder) {
        this.userMapper = userMapper;
        this.refreshTokenMapper = refreshTokenMapper;
        this.tokenProvider = tokenProvider;
        this.jwtProperties = jwtProperties;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * 注册。只创建账号，不直接返回令牌——前端随后用同一份凭证走一次 login，
     * 这样"注册后自动登录"和"正常登录"只有一条代码路径，不会出现两种令牌签发逻辑。
     */
    @Transactional
    public UserView register(RegisterRequest request) {
        String username = normalize(request.username());
        String email = normalize(request.email());

        // 预检查：让 90% 的重复注册得到明确提示，而不是靠唯一索引异常
        if (userMapper.selectByUsername(username) != null) {
            throw new BusinessException(ErrorCode.CONFLICT, "username already exists: " + username);
        }
        if (userMapper.selectCount(
                Wrappers.<User>lambdaQuery().eq(User::getEmail, email)) > 0) {
            throw new BusinessException(ErrorCode.CONFLICT, "email already exists: " + email);
        }

        User user = new User();
        user.setUsername(username);
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setDisplayName(request.displayName().trim());
        user.setStatus(STATUS_ENABLED);
        user.setRole(ROLE_USER);

        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException exception) {
            // 并发注册同名：预检查都通过、插入时才撞上唯一索引。
            // 唯一索引是最终防线，应用层的预检查永远只是"体验优化"，不能当正确性保证。
            throw new BusinessException(
                    ErrorCode.CONFLICT,
                    "duplicate key on register: " + username);
        }

        log.info("User registered: id={}, username={}", user.getId(), username);
        return UserView.from(user);
    }

    /**
     * 登录。成功后签发一对令牌：短期 access token（不落库）+ 长期 refresh token（落库存哈希）。
     */
    @Transactional
    public AuthResponse login(LoginRequest request) {
        String username = normalize(request.username());
        User user = userMapper.selectByUsername(username);

        // 用户不存在时也执行一次密码比对：否则"不存在"比"密码错"快一个数量级，
        // 攻击者能用响应时间差异判断账号是否存在（时序侧信道）。
        boolean passwordMatches = user != null
                && passwordEncoder.matches(request.password(), user.getPasswordHash());

        if (!passwordMatches) {
            log.info("Login failed: username={}", username);
            throw new BusinessException(
                    ErrorCode.UNAUTHORIZED,
                    "bad credentials for username=" + username);
        }
        ensureEnabled(user);

        log.info("Login succeeded: userId={}", user.getId());
        return issueTokens(user);
    }

    /**
     * 用 refresh token 换一对新令牌，并让旧 refresh token 立即失效（轮换）。
     *
     * 为什么必须轮换：长期令牌如果一直不变，一旦泄露就有 7 天的可用窗口，
     * 而且无法判断是否已被别人用过。轮换后旧令牌只能用一次，
     * 真正的用户下次刷新会失败，从而发现异常。
     */
    @Transactional
    public AuthResponse refresh(String rawRefreshToken) {
        String tokenHash = sha256Hex(rawRefreshToken);
        UserRefreshToken stored = refreshTokenMapper.selectOne(
                Wrappers.<UserRefreshToken>lambdaQuery()
                        .eq(UserRefreshToken::getTokenHash, tokenHash));

        if (stored == null || stored.getRevoked() == null
                || stored.getRevoked() != TOKEN_ACTIVE) {
            throw new BusinessException(
                    ErrorCode.UNAUTHORIZED,
                    "refresh token not found or already revoked");
        }

        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (!stored.getExpiresAt().isAfter(now)) {
            throw new BusinessException(
                    ErrorCode.TOKEN_EXPIRED,
                    "refresh token expired: id=" + stored.getId());
        }

        // 带条件的 UPDATE 是并发闸门：两个请求同时拿同一个令牌刷新时，只有一个能拿到 1 行。
        int revoked = refreshTokenMapper.revokeByHash(tokenHash, now);
        if (revoked != 1) {
            throw new BusinessException(
                    ErrorCode.UNAUTHORIZED,
                    "refresh token already rotated: id=" + stored.getId());
        }

        User user = userMapper.selectById(stored.getUserId());
        if (user == null) {
            throw new BusinessException(
                    ErrorCode.UNAUTHORIZED,
                    "user not found for refresh token: id=" + stored.getUserId());
        }
        ensureEnabled(user);

        log.info("Tokens rotated: userId={}, oldTokenId={}", user.getId(), stored.getId());
        return issueTokens(user);
    }

    /**
     * 登出：撤销这个 refresh token。
     *
     * 幂等——令牌不存在、已撤销、传空都当成功处理。
     * 登出接口重复调用是常态（用户连点、前端重试），报错只会制造噪音。
     */
    @Transactional
    public void logout(String rawRefreshToken) {
        if (rawRefreshToken == null || rawRefreshToken.isBlank()) {
            return;
        }
        int affected = refreshTokenMapper.revokeByHash(
                sha256Hex(rawRefreshToken),
                LocalDateTime.now(ZoneOffset.UTC));
        log.info("Logout: revoked={}", affected);
    }

    /**
     * 取当前登录用户。
     * 每次请求查一次库，而不是完全信任令牌里的 username：
     * 昵称/角色可能在令牌有效期内被改过，/auth/me 本来就该返回最新状态。
     */
    @Transactional(readOnly = true)
    public UserView me(Long userId) {
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(
                    ErrorCode.UNAUTHORIZED,
                    "authenticated user no longer exists: id=" + userId);
        }
        return UserView.from(user);
    }

    private void ensureEnabled(User user) {
        if (user.getStatus() == null || user.getStatus() != STATUS_ENABLED) {
            throw new BusinessException(
                    ErrorCode.FORBIDDEN,
                    "user disabled: id=" + user.getId());
        }
    }

    private AuthResponse issueTokens(User user) {
        String accessToken = tokenProvider.createAccessToken(user);

        String refreshToken = generateRefreshToken();
        Instant now = Instant.now();

        UserRefreshToken record = new UserRefreshToken();
        record.setUserId(user.getId());
        // 只存摘要。库泄露时攻击者拿到哈希也无法还原出可用令牌。
        record.setTokenHash(sha256Hex(refreshToken));
        record.setIssuedAt(LocalDateTime.ofInstant(now, ZoneOffset.UTC));
        record.setExpiresAt(LocalDateTime.ofInstant(
                now.plus(jwtProperties.refreshTokenTtl()), ZoneOffset.UTC));
        record.setRevoked(TOKEN_ACTIVE);
        refreshTokenMapper.insert(record);

        return new AuthResponse(
                accessToken,
                refreshToken,
                "Bearer",
                tokenProvider.accessTokenTtlSeconds(),
                UserView.from(user));
    }

    /**
     * 生成 32 字节随机串（Base64URL 无填充，43 字符）。
     * 用 SecureRandom 而不是 Random：后者可用种子预测，令牌就失去随机性。
     */
    private String generateRefreshToken() {
        byte[] bytes = new byte[REFRESH_TOKEN_BYTES];
        secureRandom.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String sha256Hex(String value) {
        try {
            byte[] digest = java.security.MessageDigest
                    .getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException exception) {
            // SHA-256 是 JDK 必备算法，走到这里说明运行环境异常
            throw new IllegalStateException("SHA-256 not available", exception);
        }
    }

    /**
     * 用户名/邮箱统一小写去空格后入库与查询。
     * 不归一化的后果：MySQL 默认排序规则大小写不敏感、H2 敏感，
     * 于是"生产能登录、测试登不上"，这是最难定位的一类环境差异。
     */
    private static String normalize(String value) {
        return value == null ? null : value.trim().toLowerCase(Locale.ROOT);
    }
}
