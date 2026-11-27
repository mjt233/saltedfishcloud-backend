package com.sfc.webshell.controller;

import com.sfc.common.constant.SfcCommonError;
import com.sfc.rpc.RPCRegistry;
import com.sfc.webshell.constans.WebShellMQTopic;
import com.sfc.webshell.model.ShellSessionRecord;
import com.sfc.webshell.service.ShellExecuteRPCService;
import com.sfc.webshell.service.ShellExecuteService;
import com.sfc.common.exception.SfcJsonException;
import com.xiaotao.saltedfishcloud.model.po.UserPrincipal;
import com.xiaotao.saltedfishcloud.service.message.broadcast.BroadcastService;
import com.xiaotao.saltedfishcloud.service.message.mq.MQService;
import com.xiaotao.saltedfishcloud.utils.SpringContextUtils;
import com.sfc.cloud.data.validation.SfcUIDValidator;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.stereotype.Component;

import jakarta.websocket.*;
import jakarta.websocket.server.PathParam;
import jakarta.websocket.server.ServerEndpoint;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
@ServerEndpoint("/api/webshell/{sessionId}")
public class WebShellEndpointHandler {
    private ShellExecuteService shellExecuteService;
    private RPCRegistry rpcRegistry;

    private BroadcastService broadcastService;

    private MQService mqService;

    private BroadcastService getBroadcastService() {
        if (broadcastService == null) {
            broadcastService = SpringContextUtils.getContext().getBean(BroadcastService.class);
        }
        return broadcastService;
    }

    private MQService getMqService() {
        if (mqService == null) {
            mqService = SpringContextUtils.getContext().getBean(MQService.class);
        }
        return mqService;
    }

    private boolean isClosed = false;

    /**
     * key - websocket sessionId, value - 消息队列订阅id
     */
    private static final Map<String, Long> subscribeIdMap = new ConcurrentHashMap<>();
    private static final Map<String, Long> broadcastSubscribeIdMap = new ConcurrentHashMap<>();

    private ShellExecuteService getShellExecutor() {
        if (shellExecuteService == null) {
            shellExecuteService = SpringContextUtils.getContext().getBean(ShellExecuteService.class);
        }
        return shellExecuteService;
    }

    private RPCRegistry getRpcRegistry() {
        if (rpcRegistry == null) {
            rpcRegistry = SpringContextUtils.getContext().getBean(RPCRegistry.class);
        }
        return rpcRegistry;
    }

    private void auth(Session wsSession, Long sessionId) throws IOException {
        UserPrincipal user = (UserPrincipal) ((UsernamePasswordAuthenticationToken) wsSession.getUserPrincipal()).getPrincipal();
        ShellSessionRecord sessionRecord = getRpcRegistry()
                .getRPCClient(ShellExecuteRPCService.class)
                .getSessionById(sessionId);
        if (sessionRecord == null) {
            throw  new SfcJsonException("找不到id为" + sessionId + "的webShell交互会话");
        }
        Long shellSessionUid = sessionRecord.getUid();
        // 共享基座的身份 SPI 只接受 uid + 是否管理员（不引入对宿主 UserPrincipal 的依赖），
        // 因此就地解包；用三元表达式保留"user 为 null = 未登录"的语义（与宿主 3 参重载一致）。
        Long currentUid = user == null ? null : user.getId();
        boolean currentIsAdmin = user != null && user.isAdmin();
        if (!SfcUIDValidator.validate(currentUid, currentIsAdmin, shellSessionUid, true)) {
            throw new SfcJsonException(SfcCommonError.SYSTEM_FORBIDDEN);
        }

    }

    @OnOpen
    public void onOpen(Session session, @PathParam("sessionId") Long sessionId) throws IOException {
        try {
            auth(session, sessionId);
        } catch (Throwable e) {
            session.getAsyncRemote().sendText(e.getMessage());
            session.close();
            return;
        }

        long mqSubscribeId = getShellExecutor().subscribeOutput(sessionId,  msg ->  {
            synchronized (session) {
                try {
                    session.getBasicRemote().sendText(msg);
                } catch (IOException ignore) { }
            }
        });
        long broadcastSubscribeId = getBroadcastService().subscribeBroadcast(WebShellMQTopic.Prefix.EXIT_BROADCAST + sessionId, msg -> {
            isClosed = true;
            getMqService().unsubscribeMessageQueue(mqSubscribeId);
            getBroadcastService().unsubscribe(broadcastSubscribeIdMap.get(session.getId()));
            try {
                session.close();
            } catch (IOException ignore) { }


        });
        subscribeIdMap.put(session.getId(), mqSubscribeId);
        broadcastSubscribeIdMap.put(session.getId(), broadcastSubscribeId);
    }

    @OnClose
    public void onClose(Session session) {
        if (isClosed) {
            return;
        }
        Long subscribeId = subscribeIdMap.get(session.getId());
        Long broadcastSubscribeId = broadcastSubscribeIdMap.get(session.getId());
        if (subscribeId != null) {
            getShellExecutor().unsubscribeOutput(subscribeId);
        }
        if (broadcastSubscribeId != null) {
            getBroadcastService().unsubscribe(broadcastSubscribeId);
        }
    }

    @OnMessage
    public void onMessage(String message, @PathParam("sessionId") Long sessionId) throws IOException {
        getShellExecutor().writeInput(sessionId, message);
    }
}
