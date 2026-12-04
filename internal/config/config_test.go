package config

import (
	"strings"
	"testing"

	"github.com/go-sql-driver/mysql"
)

func TestLegacyConfig(t *testing.T) {
	input := `{"botConfig":{"mode":"longPolling","token":"fixture"},"groupLimit":{"status":"open","whiteList":["-1001"]},"deprecatedField":true}`
	c, err := Decode(strings.NewReader(input), "")
	if err != nil {
		t.Fatal(err)
	}
	if !c.AllowsGroup("-1001") || c.AllowsGroup("-1002") {
		t.Fatal("legacy allowlist rejected an allowed group or admitted another group")
	}
}

func TestJDBC(t *testing.T) {
	values := map[string]string{
		"SPRING_DATASOURCE_URL":      "jdbc:mysql://[::1]:3308/bot?useSSL=true&characterEncoding=utf8",
		"SPRING_DATASOURCE_USERNAME": "fixture",
	}
	dsn, err := MySQLDSN(func(key string) string { return values[key] })
	if err != nil {
		t.Fatal(err)
	}
	c, err := mysql.ParseDSN(dsn)
	if err != nil {
		t.Fatal(err)
	}
	if c.Addr != "[::1]:3308" || c.User != "fixture" || c.DBName != "bot" || c.TLSConfig != "true" {
		t.Fatal("legacy connection options were not translated")
	}
}
