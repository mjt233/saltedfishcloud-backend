package com.sfc.cloud.remote.client.model;

import org.jspecify.annotations.Nullable;

/**
 * 在调用时刻捕获的用户凭证快照。
 *
 * @param token 用户令牌快照；没有时为 null
 * @param uid   用户身份头快照；没有时为 null
 */
public record InternalApiCredentials(@Nullable String token, @Nullable String uid) {
}
