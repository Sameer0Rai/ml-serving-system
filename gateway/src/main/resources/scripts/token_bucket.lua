-- Atomic token-bucket check-and-decrement.
--
-- Why this has to be a Lua script and not GET-then-SET from the app: two
-- concurrent requests for the same tenant could both read the same token
-- count before either writes back a decrement, both see enough tokens
-- available, and both get admitted -- over-admitting by however many
-- requests raced. Redis runs this whole script as a single atomic
-- operation, so the read-check-write is never split across two requests.
--
-- KEYS[1] = bucket key, e.g. "ratelimit:{tenantId}"
-- ARGV[1] = capacity (max tokens, from tier rpm)
-- ARGV[2] = refill_rate (tokens per second, capacity / 60)
-- ARGV[3] = now_ms (current time in epoch milliseconds)
-- ARGV[4] = requested (tokens this request costs, normally 1)
--
-- Returns {allowed (0/1), tokens_remaining, retry_after_seconds} as strings.

local key = KEYS[1]
local capacity = tonumber(ARGV[1])
local refill_rate = tonumber(ARGV[2])
local now_ms = tonumber(ARGV[3])
local requested = tonumber(ARGV[4])

local bucket = redis.call('HMGET', key, 'tokens', 'ts')
local tokens = tonumber(bucket[1])
local last_ts = tonumber(bucket[2])

if tokens == nil then
    tokens = capacity
    last_ts = now_ms
end

local elapsed_seconds = math.max(0, (now_ms - last_ts) / 1000.0)
tokens = math.min(capacity, tokens + elapsed_seconds * refill_rate)

local allowed = 0
local retry_after = 0
if tokens >= requested then
    tokens = tokens - requested
    allowed = 1
else
    local deficit = requested - tokens
    retry_after = deficit / refill_rate
end

redis.call('HSET', key, 'tokens', tostring(tokens), 'ts', tostring(now_ms))
-- Safety-net TTL so an idle tenant's bucket doesn't live forever.
redis.call('EXPIRE', key, 3600)

return {tostring(allowed), tostring(tokens), tostring(retry_after)}
