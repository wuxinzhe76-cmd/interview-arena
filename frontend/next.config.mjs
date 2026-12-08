/** @type {import('next').NextConfig} */
const nextConfig = {
  output: 'standalone', // Docker 部署用,生成最小化生产镜像
  // 后端 API 代理,解决跨域
  // 本地开发：默认走服务器 Nginx（80端口已通）
  // Docker 部署：构建时注入 BACKEND_INTERNAL_URL=http://backend:8080，直连后端容器
  async rewrites() {
    const backendUrl = process.env.BACKEND_INTERNAL_URL || 'http://117.72.62.12';
    return [
      {
        source: '/api/:path*',
        destination: `${backendUrl}/api/:path*`,
      },
    ];
  },
};

export default nextConfig;
