package com.shownacos.stock.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shownacos.common.dto.StockDeductResult;
import com.shownacos.common.exception.BusinessException;
import com.shownacos.common.result.ResultCode;
import com.shownacos.stock.entity.Stock;
import com.shownacos.stock.mapper.StockMapper;
import com.shownacos.stock.vo.StockVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

/**
 * 库存服务核心逻辑：
 * 1. 查询走 Redis 缓存，缓存不存在时回源数据库并写入 TTL（加随机抖动，避免缓存雪崩）；
 * 2. 扣减使用 Redisson 分布式锁 + 数据库条件更新双保险，避免超卖；
 * 3. 扣减成功后立即删除缓存，保证后续读请求能读到最新库存。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockService {

    private static final String CACHE_KEY_PREFIX = "stock:product:";
    private static final String LOCK_KEY_PREFIX = "stock:lock:";

    private final StockMapper stockMapper;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final RedissonClient redissonClient;

    @Value("${demo.cache.stock-ttl-seconds:30}")
    private long stockTtlSeconds;

    @Value("${demo.lock.wait-seconds:3}")
    private long lockWaitSeconds;

    @Value("${demo.lock.lease-seconds:10}")
    private long lockLeaseSeconds;

    public List<StockVO> listAll() {
        return stockMapper.selectList(Wrappers.<Stock>lambdaQuery().orderByAsc(Stock::getProductId))
                .stream()
                .map(this::toVO)
                .toList();
    }

    /**
     * 商品库存查询：优先读缓存，未命中回源数据库。
     */
    public StockVO detail(Long productId) {
        String cacheKey = CACHE_KEY_PREFIX + productId;
        String cached = redisTemplate.opsForValue().get(cacheKey);
        if (cached != null) {
            try {
                return objectMapper.readValue(cached, StockVO.class);
            } catch (Exception e) {
                log.warn("库存缓存反序列化失败，回源数据库: key={}", cacheKey, e);
                redisTemplate.delete(cacheKey);
            }
        }

        StockVO stockVO = toVO(getByProductId(productId));
        long ttl = stockTtlSeconds + ThreadLocalRandom.current().nextLong(10);
        try {
            redisTemplate.opsForValue().set(cacheKey, objectMapper.writeValueAsString(stockVO), Duration.ofSeconds(ttl));
        } catch (Exception e) {
            log.warn("写入库存缓存失败: key={}", cacheKey, e);
        }
        return stockVO;
    }

    /**
     * 库存扣减（Seata 分支事务入口，由订单服务通过 Feign 调用）。
     */
    public StockDeductResult deduct(Long productId, Integer quantity) {
        RLock lock = redissonClient.getLock(LOCK_KEY_PREFIX + productId);
        boolean locked = false;
        try {
            locked = lock.tryLock(lockWaitSeconds, lockLeaseSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (!locked) {
            throw new BusinessException(ResultCode.LOCK_BUSY);
        }

        try {
            int rows = stockMapper.deductStock(productId, quantity);
            if (rows == 0) {
                throw new BusinessException(ResultCode.STOCK_NOT_ENOUGH);
            }
            Stock stock = getByProductId(productId);
            // 只删除缓存而不回写，避免并发下旧值覆盖新值；下一次查询自然回源
            redisTemplate.delete(CACHE_KEY_PREFIX + productId);
            log.info("库存扣减成功: productId={}, quantity={}, remaining={}", productId, quantity, stock.getStock());
            return new StockDeductResult(productId, stock.getProductName(), stock.getPrice(), stock.getStock());
        } finally {
            if (lock.isHeldByCurrentThread()) {
                lock.unlock();
            }
        }
    }

    private Stock getByProductId(Long productId) {
        Stock stock = stockMapper.selectOne(Wrappers.<Stock>lambdaQuery().eq(Stock::getProductId, productId));
        if (stock == null) {
            throw new BusinessException(ResultCode.NOT_FOUND, "商品不存在: " + productId);
        }
        return stock;
    }

    private StockVO toVO(Stock stock) {
        return new StockVO(stock.getProductId(), stock.getProductName(), stock.getPrice(), stock.getStock());
    }
}
