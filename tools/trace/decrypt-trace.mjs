#!/usr/bin/env node
// Decrypt a MoRead session trace: node tools/trace/decrypt-trace.mjs traces/....enc [out.zip]
// Passphrase is read interactively (hidden) or from TRACE_PASSPHRASE.
// Requires Node 18+; uses only built-in crypto.

import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';

const MAGIC = Buffer.from('MOTR1', 'ascii');
const VERSION = 1;
const SALT_BYTES = 16;
const IV_BYTES = 12;
const TAG_BYTES = 16;
const ITERATIONS = 210_000;
const KEY_BYTES = 32;

function fail(message) {
  console.error(`错误：${message}`);
  process.exit(1);
}

async function readPassphrase() {
  if (process.env.TRACE_PASSPHRASE) return process.env.TRACE_PASSPHRASE;
  if (!process.stdin.isTTY) {
    return await new Promise((resolve) => {
      let data = '';
      process.stdin.setEncoding('utf8');
      process.stdin.on('data', (chunk) => { data += chunk; });
      process.stdin.on('end', () => resolve(data.replace(/\r?\n$/, '')));
    });
  }
  return await new Promise((resolve, reject) => {
    process.stdout.write('口令：');
    const stdin = process.stdin;
    stdin.setRawMode(true);
    stdin.resume();
    stdin.setEncoding('utf8');
    let value = '';
    const cleanup = () => {
      stdin.removeListener('data', onData);
      stdin.setRawMode(false);
      stdin.pause();
    };
    const onData = (chunk) => {
      for (const ch of chunk) {
        if (ch === '\r' || ch === '\n') {
          cleanup();
          process.stdout.write('\n');
          resolve(value);
          return;
        }
        if (ch === '\u0003') {
          cleanup();
          reject(new Error('已取消'));
          return;
        }
        if (ch === '\u007f' || ch === '\b') {
          value = value.slice(0, -1);
        } else {
          value += ch;
        }
      }
    };
    stdin.on('data', onData);
  });
}

async function main() {
  const inputPath = process.argv[2];
  if (!inputPath) fail('用法：node decrypt-trace.mjs <trace.enc> [out.zip]');
  const data = fs.readFileSync(inputPath);
  if (data.length < MAGIC.length + 1 + SALT_BYTES + IV_BYTES + TAG_BYTES) {
    fail('密文太短');
  }
  if (!data.subarray(0, MAGIC.length).equals(MAGIC)) fail('不是墨知追踪密文');
  if (data[MAGIC.length] !== VERSION) fail('不支持的密文版本');

  let offset = MAGIC.length + 1;
  const salt = data.subarray(offset, offset + SALT_BYTES);
  offset += SALT_BYTES;
  const iv = data.subarray(offset, offset + IV_BYTES);
  offset += IV_BYTES;
  const ciphertext = data.subarray(offset, data.length - TAG_BYTES);
  const tag = data.subarray(data.length - TAG_BYTES);

  const passphrase = await readPassphrase();
  if (!passphrase) fail('口令不能为空');

  const key = crypto.pbkdf2Sync(passphrase, salt, ITERATIONS, KEY_BYTES, 'sha256');
  const decipher = crypto.createDecipheriv('aes-256-gcm', key, iv);
  decipher.setAAD(Buffer.concat([MAGIC, Buffer.from([VERSION])]));
  decipher.setAuthTag(tag);
  let plain;
  try {
    plain = Buffer.concat([decipher.update(ciphertext), decipher.final()]);
  } catch {
    fail('口令错误或密文损坏');
  }

  const outputPath = process.argv[3] || inputPath.replace(/\.enc$/i, '') + '.zip';
  fs.mkdirSync(path.dirname(path.resolve(outputPath)), { recursive: true });
  fs.writeFileSync(outputPath, plain);
  console.log(`已解密：${outputPath}`);
  console.log('解压：unzip <zip> -d <dir>  或  tar -xf <zip> -C <dir>');
}

main().catch((error) => fail(error.message || String(error)));
