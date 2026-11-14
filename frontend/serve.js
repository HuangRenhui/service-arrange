/* 零依赖静态文件服务器，用于本地启动前端控制台 */
const http = require('http');
const fs = require('fs');
const path = require('path');

const ROOT = __dirname;
const PORT = 5173;
const HOST = '127.0.0.1';

const MIME = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'application/javascript; charset=utf-8',
  '.json': 'application/json; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.jpg': 'image/jpeg',
  '.ico': 'image/x-icon',
  '.woff2': 'font/woff2',
  '.map': 'application/json; charset=utf-8'
};

const server = http.createServer(function (req, res) {
  let urlPath;
  try {
    urlPath = decodeURIComponent(req.url.split('?')[0]);
  } catch (e) {
    urlPath = '/';
  }
  if (urlPath === '/') urlPath = '/index.html';

  /* 防目录穿越：用 relative 判断，startsWith 会被 /../frontendX 这类同前缀目录绕过 */
  const filePath = path.resolve(ROOT, '.' + urlPath);
  const relative = path.relative(ROOT, filePath);
  if (!relative || relative.startsWith('..') || path.isAbsolute(relative)) {
    res.writeHead(403); res.end('Forbidden'); return;
  }

  fs.stat(filePath, function (err, stat) {
    if (err || !stat.isFile()) {
      res.writeHead(404, { 'Content-Type': 'text/plain; charset=utf-8' });
      res.end('404 Not Found: ' + urlPath);
      return;
    }
    const ext = path.extname(filePath).toLowerCase();
    res.writeHead(200, {
      'Content-Type': MIME[ext] || 'application/octet-stream',
      'Cache-Control': 'no-cache'
    });
    const stream = fs.createReadStream(filePath);
    /* 读流异常必须有监听，否则 unhandled 'error' 会让整个静态服务器进程退出 */
    stream.on('error', function (streamErr) {
      console.error('read file fail: ' + filePath + ' - ' + streamErr.message);
      if (!res.headersSent) {
        res.writeHead(500, { 'Content-Type': 'text/plain; charset=utf-8' });
        res.end('500 Read Error');
      } else {
        res.destroy();
      }
    });
    res.on('close', function () { stream.destroy(); });
    stream.pipe(res);
  });
});

server.listen(PORT, HOST, function () {
  console.log('Service Arrangement Console');
  console.log('  Local:   http://' + HOST + ':' + PORT + '/');
  console.log('  Root:    ' + ROOT);
  console.log('Press Ctrl+C to stop.');
});

server.on('error', function (e) {
  if (e.code === 'EADDRINUSE') {
    console.error('Port ' + PORT + ' is already in use. Try another port.');
  } else {
    console.error('Server error: ' + e.message);
  }
  process.exit(1);
});
