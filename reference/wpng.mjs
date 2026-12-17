// NRTV — WPNG v5 reference decoder (pure JavaScript, no WebAssembly).
// Offline comparison with src/Wpng.kt. Requires DecompressionStream.
//
//   node reference/wpng.mjs <segment.png>
//
// Format description: docs/WPNG.md

// ---------- PNG RGB8 carrier ----------
const dv = b => new DataView(b.buffer, b.byteOffset, b.byteLength);
function paeth(a, b, c) {
  const da = Math.abs(b - c), db = Math.abs(a - c), dc = Math.abs(a + b - 2 * c);
  return da <= db && da <= dc ? a : db <= dc ? b : c;
}

// Non-interlaced RGB8 PNG -> raw RGB bytes (does not verify chunk CRCs).
export async function readCarrier(bytes) {
  const v = dv(bytes);
  if (bytes.length < 33 || v.getUint32(0) !== 0x89504e47 || v.getUint32(4) !== 0x0d0a1a0a ||
      v.getUint32(8) !== 13 || v.getUint32(12) !== 0x49484452 || bytes[24] !== 8 || bytes[25] !== 2 ||
      bytes[26] || bytes[27] || bytes[28]) throw Error('Expected non-interlaced RGB8 PNG');
  const width = v.getUint32(16), height = v.getUint32(20), stride = width * 3;
  if (!width || !height || (stride + 1) * height > 32 * 1024 * 1024) throw Error('Invalid dimensions');
  const idat = [];
  let end = false;
  for (let off = 33; off + 12 <= bytes.length;) {
    const len = v.getUint32(off), tag = v.getUint32(off + 4);
    if (off + 12 + len > bytes.length) throw Error('Truncated PNG chunk');
    if (tag === 0x49454e44) { end = true; break; }
    if (tag === 0x49444154) idat.push(bytes.subarray(off + 8, off + 8 + len));
    off += 12 + len;
  }
  if (!end || !idat.length) throw Error('Missing PNG chunks');
  const inflated = new Blob(idat).stream().pipeThrough(new DecompressionStream('deflate'));
  const raw = new Uint8Array((stride + 1) * height);
  let used = 0;
  for await (const chunk of inflated) { raw.set(chunk, used); used += chunk.length; }
  if (used !== raw.length) throw Error('Invalid scanline data');
  const rgb = new Uint8Array(stride * height);
  let k = 0;
  for (let y = 0; y < height; y++) {
    const filter = raw[k++];
    if (filter > 4) throw Error('Unknown PNG filter');
    for (let x = 0; x < stride; x++) {
      const i = y * stride + x;
      const a = x >= 3 ? rgb[i - 3] : 0, b = y ? rgb[i - stride] : 0;
      const c = x >= 3 && y ? rgb[i - stride - 3] : 0;
      const pred = filter === 0 ? 0 : filter === 1 ? a : filter === 2 ? b :
        filter === 3 ? (a + b) >>> 1 : paeth(a, b, c);
      rgb[i] = raw[k++] + pred;
    }
  }
  return { width, height, rgb };
}


// ---------- WPNG ----------

const u32 = n => n >>> 0;
const rotl = (x, n) => u32((x << n) | (x >>> (32 - n)));
const rotr = (x, n) => u32((x >>> n) | (x << (32 - n)));
const le32 = (b, i) => (b[i] | b[i+1] << 8 | b[i+2] << 16 | b[i+3] << 24) >>> 0;
const be32 = (b, i) => ((b[i] << 24) | (b[i+1] << 16) | (b[i+2] << 8) | b[i+3]) >>> 0;
const put32 = (b, i, x) => { b[i]=x&255; b[i+1]=(x>>>8)&255; b[i+2]=(x>>>16)&255; b[i+3]=(x>>>24)&255; };
const put64 = (b, i, x) => { put32(b,i,Number(x & 0xffffffffn)); put32(b,i+4,Number((x>>32n)&0xffffffffn)); };
const hex = s => Uint8Array.from(s.match(/../g), x => parseInt(x,16));
const toHex = b => Array.from(b, x => x.toString(16).padStart(2,'0')).join('');

// ---- key 1 (extracted algorithm, not video encryption key) ----
const KCONST = [
  -3711651879122168987n, -8568748749562348169n, -301844203640448633n, -5761200633279394615n,
  -8250208143241542155n, 5861988581970294110n, -1133011642528596853n, 6569127862301336830n
].map(x => BigInt.asUintN(64, x));
export function deriveK1() {
  const b = new Uint8Array(32);
  const words = [KCONST[6]^KCONST[7], KCONST[0]^KCONST[1], KCONST[4]^KCONST[5], KCONST[2]^KCONST[3]];
  words.forEach((w, i) => put64(b, i*8, w));
  return b;
}

// ---- BLAKE3, single chunk (our inputs are 18 and 24 bytes) ----
const IV = [0x6A09E667,0xBB67AE85,0x3C6EF372,0xA54FF53A,0x510E527F,0x9B05688C,0x1F83D9AB,0x5BE0CD19];
const PERM = [2,6,3,10,7,0,4,13,1,11,12,5,9,14,15,8];
function g(s,a,b,c,d,x,y) {
  s[a]=u32(s[a]+s[b]+x); s[d]=rotr(s[d]^s[a],16);
  s[c]=u32(s[c]+s[d]); s[b]=rotr(s[b]^s[c],12);
  s[a]=u32(s[a]+s[b]+y); s[d]=rotr(s[d]^s[a],8);
  s[c]=u32(s[c]+s[d]); s[b]=rotr(s[b]^s[c],7);
}
function blake3Compress(cv, block, counter, blockLen, flags) {
  const m = new Uint32Array(16);
  for (let i=0;i<16;i++) m[i]=le32(block,i*4);
  const s = new Uint32Array(16);
  s.set(cv,0); s.set(IV.slice(0,4),8);
  s[12]=Number(counter & 0xffffffffn); s[13]=Number(counter>>32n); s[14]=blockLen; s[15]=flags;
  for (let r=0;r<7;r++) {
    g(s,0,4,8,12,m[0],m[1]); g(s,1,5,9,13,m[2],m[3]); g(s,2,6,10,14,m[4],m[5]); g(s,3,7,11,15,m[6],m[7]);
    g(s,0,5,10,15,m[8],m[9]); g(s,1,6,11,12,m[10],m[11]); g(s,2,7,8,13,m[12],m[13]); g(s,3,4,9,14,m[14],m[15]);
    if (r<6) { const t=Array.from(m); for (let i=0;i<16;i++) m[i]=t[PERM[i]]; }
  }
  const out = new Uint8Array(64);
  for (let i=0;i<8;i++) {
    put32(out,i*4,u32(s[i]^s[i+8]));
    put32(out,(i+8)*4,u32(s[i+8]^cv[i]));
  }
  return out;
}
export function keyedB3(key, input, outLen=32) {
  if (input.length > 64) throw Error('only single chunk supported');
  const block = new Uint8Array(64);
  block.set(input);
  const cv = new Uint32Array(8);
  for (let i=0;i<8;i++) cv[i]=le32(key,i*4);
  const out = blake3Compress(cv, block, 0n, input.length, 16|1|2|8);
  return out.slice(0,outLen);
}

// ---- ChaCha20 / HChaCha20 ----
const C = [0x61707865,0x3320646e,0x79622d32,0x6b206574];
function qr(x,a,b,c,d) {
  x[a]=u32(x[a]+x[b]); x[d]=rotl(x[d]^x[a],16);
  x[c]=u32(x[c]+x[d]); x[b]=rotl(x[b]^x[c],12);
  x[a]=u32(x[a]+x[b]); x[d]=rotl(x[d]^x[a],8);
  x[c]=u32(x[c]+x[d]); x[b]=rotl(x[b]^x[c],7);
}
function chachaRounds(s) {
  for (let i=0;i<10;i++) {
    qr(s,0,4,8,12); qr(s,1,5,9,13); qr(s,2,6,10,14); qr(s,3,7,11,15);
    qr(s,0,5,10,15); qr(s,1,6,11,12); qr(s,2,7,8,13); qr(s,3,4,9,14);
  }
}
function chachaState(key, nonce12, counter) {
  const s = new Uint32Array(16);
  s.set(C,0);
  for (let i=0;i<8;i++) s[4+i]=le32(key,i*4);
  s[12]=counter>>>0; for (let i=0;i<3;i++) s[13+i]=le32(nonce12,i*4);
  return s;
}
function chachaBlock(key, nonce12, counter) {
  const init = chachaState(key,nonce12,counter);
  const s = new Uint32Array(init);
  chachaRounds(s);
  for (let i=0;i<16;i++) s[i]=u32(s[i]+init[i]);
  const out=new Uint8Array(64);
  for (let i=0;i<16;i++) put32(out,i*4,s[i]);
  return out;
}
function hchacha(key, nonce16) {
  const s = new Uint32Array(16);
  s.set(C,0);
  for (let i=0;i<8;i++) s[4+i]=le32(key,i*4);
  for (let i=0;i<4;i++) s[12+i]=le32(nonce16,i*4);
  chachaRounds(s);
  const out=new Uint8Array(32);
  for (const [i,a] of [0,1,2,3,12,13,14,15].entries()) put32(out,i*4,s[a]);
  return out;
}
export function xchachaBlock(key, nonce24, counter) {
  const sub = hchacha(key, nonce24.subarray(0,16));
  const n12 = new Uint8Array(12); n12.set(nonce24.subarray(16,24),4);
  return chachaBlock(sub,n12,counter);
}
function xorStream(key, nonce24, counter, data) {
  const out = new Uint8Array(data.length);
  for (let off=0;off<data.length;off+=64) {
    const ks=xchachaBlock(key,nonce24,counter++);
    const n=Math.min(64,data.length-off);
    for (let i=0;i<n;i++) out[off+i]=data[off+i]^ks[i];
  }
  return out;
}
export function poly1305(key, msg) {
  const r=BigInt('0x'+toHex(Uint8Array.from(key.slice(0,16)).map((x,i)=>i===3||i===7||i===11||i===15?x&0x0f:i===4||i===8||i===12?x&0xfc: x).reverse()));
  const s=BigInt('0x'+Array.from(key.slice(16,32)).reverse().map(x=>x.toString(16).padStart(2,'0')).join(''));
  const p=(1n<<130n)-5n;
  let a=0n;
  for (let off=0;off<msg.length;off+=16) {
    const n=Math.min(16,msg.length-off);
    let x=0n;
    for (let i=0;i<n;i++) x |= BigInt(msg[off+i])<<(8n*BigInt(i));
    x |= 1n << BigInt(8*n);
    a=((a+x)*r)%p;
  }
  a=(a+s)&((1n<<128n)-1n);
  const out=new Uint8Array(16);
  for (let i=0;i<16;i++) { out[i]=Number(a&255n); a>>=8n; }
  return out;
}
function pad16(n) { return (16-(n%16))%16; }
function xchachaPolyDecrypt(key, nonce24, ciphertext, tag, aad) {
  const polyKey = xchachaBlock(key,nonce24,0).slice(0,32);
  const mac = new Uint8Array(aad.length + pad16(aad.length) + ciphertext.length + pad16(ciphertext.length) + 16);
  let p=0;
  mac.set(aad,p); p+=aad.length+pad16(aad.length);
  mac.set(ciphertext,p); p+=ciphertext.length+pad16(ciphertext.length);
  let len=BigInt(aad.length); for(let i=0;i<8;i++){mac[p++]=Number((len>>8n*BigInt(i))&255n);}
  len=BigInt(ciphertext.length); for(let i=0;i<8;i++){mac[p++]=Number((len>>8n*BigInt(i))&255n);}
  const expected=poly1305(polyKey,mac);
  let diff=0; for(let i=0;i<16;i++) diff |= expected[i]^tag[i];
  if (diff!==0) throw Error('Poly1305 tag mismatch');
  return xorStream(key,nonce24,1,ciphertext);
}

// ---- block permutation ----
export function shuffleOrder(seed, n) {
  let state = seed; // BigInt u64
  const base = new Uint32Array(16);
  base[0]=0x61707865; base[1]=0x3320646e; base[2]=0x79622d32; base[3]=0x6b206574;
  const MASK64=(1n<<64n)-1n;
  for (let i=4;i<12;i++) {
    state = (state * 6364136223846793005n + 11634580027462260723n) & MASK64;
    const v = Number((state>>45n)^(state>>27n));
    base[i] = rotr(u32(v), Number(state>>59n));
  }
  let idx=16; const buf=new Uint32Array(16);
  const next=()=>{
    if(idx===16){
      buf.set(base);
      const qr=(x,a,b,c,d)=>{
        x[a]=u32(x[a]+x[b]); x[d]=rotl(x[d]^x[a],16); x[c]=u32(x[c]+x[d]); x[b]=rotl(x[b]^x[c],12);
        x[a]=u32(x[a]+x[b]); x[d]=rotl(x[d]^x[a],8); x[c]=u32(x[c]+x[d]); x[b]=rotl(x[b]^x[c],7);
      };
      for(let i=0;i<6;i++){
        for(let j=0;j<4;j++) qr(buf,j,4+j,8+j,12+j);
        for(let j=0;j<4;j++) qr(buf,j,4+(j+1)%4,8+(j+2)%4,12+(j+3)%4);
      }
      for(let i=0;i<16;i++) buf[i]=u32(buf[i]+base[i]);
      base[12]=u32(base[12]+1); idx=0;
    }
    idx++; return buf[idx-1]>>>0;
  };
  const order=new Uint32Array(n); for(let i=0;i<n;i++) order[i]=i;
  for(let i=n;i>=2;i--){
    const v = i>>>0;
    const zone = u32((v << Math.clz32(v)) - 1);
    while(true){
      const prod = BigInt(next()) * BigInt(v);
      const lo = Number(prod & 0xffffffffn), hi = Number(prod >> 32n);
      if(lo <= zone){ const t=order[i-1]; order[i-1]=order[hi]; order[hi]=t; break; }
    }
  }
  return order;
}

export async function decodeWpng(pngBytes, { debug = false, k1 = deriveK1() } = {}) {
  const img = await readCarrier(pngBytes);
  const rgb = img.rgb;
  if (rgb[0] !== 5) throw Error('Unsupported WPNG version');
  const nameLen=rgb[47], start=48+nameLen;
  if (nameLen<1 || nameLen>128 || start+48>rgb.length) throw Error('Bad WPNG header');
  const msg=rgb.subarray(1,19);
  const k2=keyedB3(k1,msg,32);
  const nonce=rgb.subarray(19,43);
  const nonceFlip=new Uint8Array(nonce); nonceFlip[0]^=1;
  const maskBytes=xchachaBlock(k2,nonceFlip,1);
  const mask=be32(maskBytes,0);
  const blocksLen=(be32(rgb,43)^mask)>>>0;
  if(blocksLen<4096 || blocksLen>0x1000000 || blocksLen%4096!==0 || start+blocksLen>rgb.length) throw Error('Bad block span');
  const n=blocksLen/4096;
  const seedHash=keyedB3(k2,nonce,32);
  let seed=0n; for(let i=7;i>=0;i--) seed=(seed<<8n)|BigInt(seedHash[i]);
  const order=shuffleOrder(seed,n);
  const inner=new Uint8Array(blocksLen);
  for(let a=0;a<n;a++) inner.set(rgb.subarray(start+a*4096,start+(a+1)*4096), order[a]*4096);
  const N=be32(inner,0);
  if(N<564 || N>0x1000000 || 4+N+16>blocksLen) throw Error('Bad plaintext length');
  const ciphertext=inner.subarray(4,4+N);
  const tag=inner.subarray(4+N,4+N+16);
  const innerPad=inner.subarray(20+N);
  const outerPad=rgb.subarray(start+blocksLen);
  const aadLen=nameLen+19+4+8+4+innerPad.length+outerPad.length;
  const aad=new Uint8Array(aadLen); let p=0;
  aad.set(rgb.subarray(48,start),p); p+=nameLen;
  aad.set(rgb.subarray(0,19),p); p+=19;
  aad.set(rgb.subarray(43,47),p); p+=4;
  aad[p++]=(img.width>>>24)&255; aad[p++]=(img.width>>>16)&255; aad[p++]=(img.width>>>8)&255; aad[p++]=img.width&255;
  aad[p++]=(img.height>>>24)&255; aad[p++]=(img.height>>>16)&255; aad[p++]=(img.height>>>8)&255; aad[p++]=img.height&255;
  aad.set(inner.subarray(0,4),p); p+=4;
  aad.set(innerPad,p); p+=innerPad.length;
  aad.set(outerPad,p);
  if(debug) console.log({blocksLen,N,n,aadLen});
  const plain=xchachaPolyDecrypt(k2,nonce,ciphertext,tag,aad);
  if(plain.length!==N || plain.length<564 || plain.length%188!==0) throw Error('Bad MPEG-TS length');
  for(let i=0;i<plain.length;i+=188) if(plain[i]!==0x47) throw Error('Bad MPEG-TS sync');
  return plain;
}

if (typeof process !== 'undefined' && process.argv[1] && /wpng\.mjs$/.test(process.argv[1])) {
  const fs=await import('node:fs');
  const crypto=await import('node:crypto');
  const input=fs.readFileSync(process.argv[2]);
  const out=await decodeWpng(input,{debug:true});
  console.log('TS bytes',out.length,'sha256',crypto.createHash('sha256').update(out).digest('hex'));
}
