package com.npechecker.callgraph;

/**
 * 外部模块提供调用边数据的接口。
 */
public interface CallEdgeProvider {
    CallEdgeInput load();
}
