# syntax=docker/dockerfile:1
# 使用Maven + Eclipse Temurin 17基础镜像进行构建
FROM maven:3.9.14-eclipse-temurin-17 AS build

# 设置工作目录
WORKDIR /app

# 限制构建期 Maven 内存，避免低配 VPS 触发 swap 卡顿
ENV MAVEN_OPTS="-Xms128m -Xmx384m"

# 先复制 pom.xml 并缓存依赖（pom.xml 未改动时后续升级直接秒过）
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -B -q dependency:go-offline || true

# 复制源代码
COPY src/ src/

# 执行 Maven 打包（测试已在开发机/CI 全量验证，容器构建跳过测试并复用 .m2 缓存）
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests -Dmaven.test.skip=true package

# 使用Eclipse Temurin 17运行时镜像
FROM eclipse-temurin:17-jre-jammy

# 安装中文字体
RUN apt-get update \
 && apt-get install -y --no-install-recommends fonts-wqy-microhei \
 && rm -rf /var/lib/apt/lists/*

# 设置应用的目录结构
WORKDIR /app

# 从构建阶段复制构建的jar文件和src目录
COPY --from=build /app/target/*.jar app.jar
COPY --from=build /app/src/ /app/src/

# 设置Java的Headless模式（key=value 写法）
ENV JAVA_TOOL_OPTIONS="-Djava.awt.headless=true"

# 设置启动命令
ENTRYPOINT ["java", "-jar", "app.jar"]
