# ===== 前端 Dockerfile(多阶段构建)=====

# 第一阶段:安装依赖
FROM node:20-alpine AS deps
ARG HTTP_PROXY
ARG HTTPS_PROXY
ENV HTTP_PROXY=${HTTP_PROXY} HTTPS_PROXY=${HTTPS_PROXY}
WORKDIR /app
COPY package*.json ./
RUN npm install --registry=https://registry.npmmirror.com --no-audit --no-fund

# 第二阶段:构建
FROM node:20-alpine AS builder
# 构建时注入后端地址（rewrites 在构建期固化），默认直连后端容器
ARG BACKEND_INTERNAL_URL=http://backend:8080
ENV BACKEND_INTERNAL_URL=${BACKEND_INTERNAL_URL}
WORKDIR /app
COPY --from=deps /app/node_modules ./node_modules
COPY . .
RUN npm run build

# 第三阶段:运行(只保留生产文件)
FROM node:20-alpine AS runner
WORKDIR /app
ENV NODE_ENV=production
# Next.js standalone 默认读 HOSTNAME（Docker 会注入容器ID），显式绑定所有网卡
ENV HOSTNAME=0.0.0.0
COPY --from=builder /app/.next/standalone ./
COPY --from=builder /app/.next/static ./.next/static
RUN mkdir -p public
EXPOSE 3000
CMD ["node", "server.js"]
