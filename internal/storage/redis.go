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
