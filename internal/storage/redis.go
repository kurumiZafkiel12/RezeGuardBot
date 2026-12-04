package storage

import (
	"context"
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"

	"github.com/redis/go-redis/v9"
)

type Redis struct{ Client *redis.Client }

type MatrixHit struct {
	User    int64
	Message int
}

var matrixScript = redis.NewScript(`redis.replicate_commands()
local t=redis.call('TIME')
local ms=t[1]*1000+math.floor(t[2]/1000)
redis.call('ZREMRANGEBYSCORE',KEYS[1],'-inf',ms-90000)
local items=redis.call('ZRANGE',KEYS[1],0,-1)
local prefix=ARGV[1]..':'
local own={}
local unique={}
local count=0
for _,v in ipairs(items) do
 local uid=string.match(v,'^([^:]+):')
 if not unique[uid] then unique[uid]=true;count=count+1 end
 if uid==ARGV[1] then table.insert(own,v) end
end
if #own>=16 then redis.call('ZREM',KEYS[1],own[1]) end
redis.call('ZADD',KEYS[1],'NX',ms,prefix..ARGV[2])
redis.call('PEXPIRE',KEYS[1],90000)
if not unique[ARGV[1]] then count=count+1 end
if count<3 then return {} end
items=redis.call('ZRANGE',KEYS[1],0,-1)
redis.call('DEL',KEYS[1])
return items`)

func (r Redis) Matrix(ctx context.Context, key string, user int64, message int) ([]MatrixHit, error) {
	items, err := matrixScript.Run(ctx, r.Client, []string{key}, user, message).StringSlice()
	if err != nil {
		return nil, err
	}
	var hits []MatrixHit
	for _, raw := range items {
		u, m, ok := strings.Cut(raw, ":")
		uid, e1 := strconv.ParseInt(u, 10, 64)
		mid, e2 := strconv.Atoi(m)
		if !ok || e1 != nil || e2 != nil || uid <= 0 || mid <= 0 {
			return nil, errors.New("invalid Redis matrix entry")
		}
		hits = append(hits, MatrixHit{User: uid, Message: mid})
	}
	return hits, nil
}

var slowScript = redis.NewScript(`local marker=redis.call('GET',KEYS[1])
if marker then return marker~=ARGV[1] and 1 or 0 end
redis.call('SET',KEYS[1],ARGV[1],'PX',ARGV[2])
return 0`)

func (r Redis) Slow(ctx context.Context, key, marker string, window time.Duration) (bool, error) {
	result, err := slowScript.Run(ctx, r.Client, []string{key}, marker, window.Milliseconds()).Int()
	return result == 1, err
}

func (r Redis) Claim(ctx context.Context, key string, ttl time.Duration) (bool, error) {
	return r.Client.SetNX(ctx, key, "1", ttl).Result()
}

func (r Redis) LegacyCaptcha(ctx context.Context, group, user int64) (int, int, error) {
	raw, err := r.Client.Get(ctx, fmt.Sprintf("reze:captcha:session:%d:%d", user, group)).Result()
	if errors.Is(err, redis.Nil) {
		return 0, 0, nil
	}
	if err != nil {
		return 0, 0, err
	}
	attempt, message, ok := strings.Cut(raw, ":")
	if !ok {
		return 0, 0, errors.New("malformed legacy captcha value")
	}
	parse := func(n string) (int, error) {
		if n == "" {
			return 0, nil
		}
		value, err := strconv.Atoi(n)
		if err != nil || value < 0 {
			return 0, errors.New("invalid legacy captcha field")
		}
		return value, nil
	}
	a, err := parse(attempt)
	if err != nil {
		return 0, 0, err
	}
	m, err := parse(message)
	return a, m, err
}
