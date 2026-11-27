package com.xiaotao.saltedfishcloud.service.config;

import com.sfc.common.annotations.ConfigProperty;
import com.sfc.common.annotations.ConfigPropertyEntity;
import com.sfc.common.utils.PropertyUtils;
import com.xiaotao.saltedfishcloud.config.SysRuntimeConfig;
import com.sfc.common.constant.ConfigInputType;
import com.xiaotao.saltedfishcloud.constant.MQTopicConstants;
import com.xiaotao.saltedfishcloud.dao.jpa.ConfigRepo;
import com.xiaotao.saltedfishcloud.model.po.Config;
import com.xiaotao.saltedfishcloud.enums.ProtectLevel;
import com.xiaotao.saltedfishcloud.enums.StoreMode;
import com.xiaotao.saltedfishcloud.ext.PluginManager;
import com.xiaotao.saltedfishcloud.model.NameValueType;
import com.xiaotao.saltedfishcloud.model.Pair;
import com.sfc.common.model.PluginConfigNodeInfo;
import com.xiaotao.saltedfishcloud.service.message.broadcast.BroadcastService;
import com.xiaotao.saltedfishcloud.utils.*;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.context.event.ApplicationStartedEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.lang.reflect.Field;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import com.sfc.common.utils.SfcClassUtils;
import com.sfc.common.utils.SfcFunc;
import com.sfc.common.utils.SfcMapperHolder;
import com.sfc.common.utils.SfcTypeUtils;

/**
 * 配置服务实现类
 * TODO 监听机制实现线程安全
 */
@Service
@Slf4j
public class ConfigServiceImpl implements ConfigService, InitializingBean {
    private static final String LOG_PREFIX = "[配置服务]";
    @Resource
    private ConfigRepo configDao;
    @Resource
    @Lazy
    private StoreTypeSwitch storeTypeSwitch;

    @Resource
    private PluginManager pluginManager;

    @Resource
    private BroadcastService broadcastService;

    /**
     * 是否为开发环境
     */
    private Boolean isInDevelop = null;

    private final ArrayList<Consumer<Pair<String, String>>> listeners = new ArrayList<>();
    private final Map<String, List<Consumer<String>>> configBeforeSetListeners = new ConcurrentHashMap<>();
    private final Map<String, List<Consumer<String>>> configAfterSetListeners = new ConcurrentHashMap<>();

    @Override
    public void addConfigSetListener(Consumer<Pair<String, String>> listener) {
        listeners.add(listener);
    }

    @Override
    public void addBeforeSetListener(String key, Consumer<String> listener) {
        List<Consumer<String>> consumers = configBeforeSetListeners.computeIfAbsent(key, k -> new LinkedList<>());
        consumers.add(listener);
    }

    @Override
    public void addAfterSetListener(String key, Consumer<String> listener) {
        List<Consumer<String>> consumers = configAfterSetListeners.computeIfAbsent(key, k -> new LinkedList<>());
        consumers.add(listener);
    }

    @Override
    public List<PluginConfigNodeInfo> listPluginConfig() {
        Map<String, String> allConfig = getAllConfig();
        if (getIsInDevelop()) {
            pluginManager.refreshPluginConfig();
        }

        return pluginManager.listAllPlugin().stream().map(e -> {
            PluginConfigNodeInfo configNodeInfo = new PluginConfigNodeInfo();
            configNodeInfo.setAlias(e.getAlias());
            configNodeInfo.setName(e.getName());
            configNodeInfo.setIcon(e.getIcon());
            configNodeInfo.setGroups(pluginManager.getPluginConfigNodeGroup(e.getName()));
            configNodeInfo.getGroups().stream()
                    .flatMap(group -> Optional.ofNullable(group.getNodes()).stream().flatMap(Collection::stream))
                    .flatMap(group -> Optional.ofNullable(group.getNodes()).stream().flatMap(Collection::stream))
                    .forEach(node -> node.setValue(allConfig.get(node.getName())));
            return configNodeInfo;
        }).collect(Collectors.toList());
    }

    @Override
    public Map<String, String> listConfig(Collection<String> keys) {
        return configDao.findByItemKeyIn(keys)
                .stream()
                .collect(Collectors.toMap(Config::getItemKey, Config::getItemValue, (oldVal, newVal) -> newVal));
    }

    /**
     * 获取存在的所有配置
     */
    @Override
    public Map<String, String> getAllConfig() {
        Map<String, String> dbConfig = configDao.getAllConfig().stream().collect(Collectors.toMap(
                Config::getItemKey,
                Config::getItemValue
        ));

        Map<String, String> res = new ConcurrentHashMap<>();
        pluginManager.getAllPlugin()
                .keySet()
                .stream()
                .flatMap(e -> Optional.ofNullable(pluginManager.getPluginConfigNodeGroup(e)).orElse(Collections.emptyList()).stream())
                .flatMap(e -> Optional.ofNullable(e.getNodes()).orElseGet(Collections::emptyList).stream())
                .flatMap(e -> Optional.ofNullable(e.getNodes()).orElseGet(Collections::emptyList).stream())
                 .forEach(e -> {
                     if (res.containsKey(e.getName())) {
                         throw new IllegalArgumentException("存在同名配置项 - " + e.getName() );
                     } else {
                         res.put(e.getName(), dbConfig.getOrDefault(e.getName(), Optional.ofNullable(e.getDefaultValue()).orElse("")));
                     }
                 });
        return res;
    }

    /**
     * 从配置表读取一个配置项的值
     * @param key   配置名
     * @return      结果
     */
    @Override
    public String getConfig(String key) {
        return configDao.getConfigure(key);
    }

    /**
     * 设置一个配置项
     * @param key       配置项
     * @param value     配置值
     */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public boolean setConfig(String key, String value) {

        // 发布更新消息到所有的订阅者（执行监听回调），大大降低耦合度，无代码侵害
        for (Consumer<Pair<String, String>> listener : listeners) {
            listener.accept(new Pair<>(key, value));
        }
        for (Consumer<String> c : configBeforeSetListeners.getOrDefault(key, Collections.emptyList())) {
            c.accept(value);
        }
        configDao.setConfigure(key, value);
        log.info("{}配置{}变更为 {}", LOG_PREFIX, key, value);
        broadcastService.sendBroadcast(MQTopicConstants.CONFIG_CHANGE, new NameValueType<>(key, value));
        return true;
    }

    /**
     * 订阅配置变更事件处理
     */
    @EventListener(ApplicationStartedEvent.class)
    public void subscribeConfigSetEvent() {
        broadcastService.subscribeBroadcast(MQTopicConstants.CONFIG_CHANGE, msg -> {
            NameValueType<String> nameValue = msg.body();
            log.info("{}配置项{}设置值：{}", LOG_PREFIX, nameValue.getName(), nameValue.getValue());
            for (Consumer<String> c : configAfterSetListeners.getOrDefault(nameValue.getName(), Collections.emptyList())) {
                try {
                    c.accept(nameValue.getValue());
                } catch (Throwable e) {
                    log.error("{}配置项{}值设置后置处理出错，变更内容：{}，错误", LOG_PREFIX, nameValue.getName(), nameValue.getValue(), e);
                }
            }
        });
    }

    @Override
    public boolean batchSetConfig(List<NameValueType<String>> configList) throws IOException {
        for (NameValueType<String> config : configList) {
            setConfig(config.getName(), config.getValue());
        }
        return false;
    }

    /**
     * 设置存储类型
     * @param type 存储类型
     * @return true表示切换成功，false表示切换被忽略
     * @throws IllegalStateException 数据库配置表无相关信息
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean setStoreType(StoreMode type) throws IOException {
        String origin = this.getConfig(StoreMode.getConfigKey(), StoreMode.UNIQUE.toString());
        if (origin == null) {
            throw new IllegalStateException("数据配置表无信息，请重启服务器");
        }
        StoreMode storeMode = StoreMode.valueOf(origin);
        if (storeMode == type) {
            log.info("忽略的存储切换：{} -> {}", storeMode, type);
            return false;
        }
        log.info("存储切换：{} -> {}", storeMode, type.toString());
        try {
            SysRuntimeConfig.getInstance().setProtectModeLevel(ProtectLevel.DATA_MOVING);
            configDao.setConfigure(StoreMode.getConfigKey(), type.toString());
            storeTypeSwitch.switchTo(type);
            SysRuntimeConfig.getInstance().setProtectModeLevel(ProtectLevel.OFF);
        } catch (IOException | RuntimeException e) {
            SysRuntimeConfig.getInstance().setProtectModeLevel(ProtectLevel.OFF);
            throw e;
        }
        return true;
    }

    @Override
    public void afterPropertiesSet() throws Exception {

    }


    private boolean getIsInDevelop() {
        if (isInDevelop == null) {
            isInDevelop = Arrays.asList(SpringContextUtils.getContext().getEnvironment().getActiveProfiles())
                    .contains("develop");
        }
        return isInDevelop;
    }

    @Override
    public void bindPropertyEntity(Object bean) {
        ConfigPropertyEntity entity = bean.getClass().getAnnotation(ConfigPropertyEntity.class);
        for (Field field : SfcClassUtils.getAllFields(bean.getClass())) {
            ConfigProperty property = field.getAnnotation(ConfigProperty.class);
            if (property == null) {
                continue;
            }
            String configName = PropertyUtils.getConfigName(entity, property, field.getName());
            field.setAccessible(true);
            Consumer<String> configConsumer = newVal -> {
                try {
                    if (newVal == null) {
                        String defaultValue = property.defaultValue();
                        log.warn("{}配置项{}设置了null值，将设定回默认值：{}", LOG_PREFIX, configName, defaultValue);
                        field.set(bean, SfcTypeUtils.convert(field.getType(), defaultValue));
                    } else {
                        field.set(bean, SfcTypeUtils.convert(field.getType(), newVal));
                    }
                } catch (IllegalAccessException e) {
                    log.error("{}绑定配置实体字段 [{}] 值设置失败, 配置项:{}", LOG_PREFIX, field.getName(), configName, e);
                }
            };

            addAfterSetListener(configName, configConsumer);
            configConsumer.accept(getConfig(configName, property.defaultValue()));
        }
    }


    @Override
    public <T, R> void addAfterSetListener(SfcFunc<T, R> keyLambdaFunc, Consumer<R> listener) {
        PropertyUtils.ConfigFieldMeta meta = PropertyUtils.parseLambdaConfigNameMeta(keyLambdaFunc);
        Function<String, R> convertFunc = convertValTypeFunc(meta);
        addAfterSetListener(meta.getConfigName(), rawVal -> listener.accept(convertFunc.apply(rawVal)));
    }

    @SuppressWarnings("unchecked")
    private <R> Function<String,R> convertValTypeFunc(PropertyUtils.ConfigFieldMeta meta) {
        Class<?> targetType = meta.getField().getType();
        if(SfcTypeUtils.isSupportConvert(targetType)) {
            return rawVal -> (R)SfcTypeUtils.convert(targetType, rawVal);
        } else if (ConfigInputType.FORM.equals(meta.getConfigProperty().inputType())) {
            return rawVal -> {
                try {
                    if (rawVal == null) {
                        return null;
                    }
                    return (R) SfcMapperHolder.parseJson(rawVal, targetType);
                } catch (IOException e) {
                    throw new IllegalArgumentException(e);
                }
            };
        } else {
            throw new IllegalArgumentException("不支持将字符串类型转换为" + targetType);
        }
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T, R> R getConfig(SfcFunc<T, R> keyLambdaFunc) {
        PropertyUtils.ConfigFieldMeta meta = PropertyUtils.parseLambdaConfigNameMeta(keyLambdaFunc);
        return ((Function<String, R>) convertValTypeFunc(meta)).apply(getConfig(meta.getConfigName()));
    }

    @Override
    public <T, R> R getConfig(SfcFunc<T, R> keyLambdaFunc, R defaultValue) {
        return Optional
                .ofNullable(getConfig(keyLambdaFunc))
                .orElse(defaultValue);
    }

    @Override
    public <T, R> boolean setConfig(SfcFunc<T, R> keyLambdaFunc, R value) {
        PropertyUtils.ConfigFieldMeta meta = PropertyUtils.parseLambdaConfigNameMeta(keyLambdaFunc);
        return setConfig(meta.getConfigName(), SfcTypeUtils.toString(value));
    }

    @Override
    public <T, R> void addBeforeSetListener(SfcFunc<T, R> keyLambdaFunc, Consumer<R> listener) {
        PropertyUtils.ConfigFieldMeta meta = PropertyUtils.parseLambdaConfigNameMeta(keyLambdaFunc);
        Function<String, R> convertFunc = convertValTypeFunc(meta);
        addBeforeSetListener(meta.getConfigName(), rawVal -> listener.accept(convertFunc.apply(rawVal)));
    }
}

