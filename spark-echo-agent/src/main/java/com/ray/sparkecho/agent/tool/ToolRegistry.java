package com.ray.sparkecho.agent.tool;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 场景化工具注册表（前台伴学只注册只读工具，后台复盘注册读写工具）。
 */
public class ToolRegistry {

    // 按注册顺序保存工具名 -> 工具实例，构造完成后转为不可变 Map 防止运行期被误改
    private final Map<String, AgentTool> tools;

    public ToolRegistry(Collection<AgentTool> toolList) {
        Map<String, AgentTool> map = new LinkedHashMap<>();
        if (toolList != null) {
            for (AgentTool tool : toolList) {
                if (map.put(tool.name(), tool) != null) {
                    throw new IllegalArgumentException("重复注册的工具名: " + tool.name());
                }
            }
        }
        this.tools = Collections.unmodifiableMap(map);
    }

    public static ToolRegistry empty() {
        return new ToolRegistry(List.of());
    }

    public static ToolRegistry of(AgentTool... tools) {
        return new ToolRegistry(List.of(tools));
    }

    public Optional<AgentTool> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    public List<AgentTool> all() {
        return List.copyOf(tools.values());
    }
}
