// 시연 시설 사진을 받아 세로 3:4 JPEG(최대 1080x1440)로 잘라 public/images/facility/ 에 둔다 (커밋하지 않는다).
// 실행: cd frontend && npm run images:facility
import { mkdir, readFile, writeFile, stat } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import path from 'node:path'
import sharp from 'sharp'

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..')
const outDir = path.join(root, 'frontend/public/images/facility')
// 원본보다 크게 늘리지 않고, 가운데를 3:4로 자른다.
const toPortrait = async (input) => {
  const upright = await sharp(input).rotate().toBuffer()
  const meta = await sharp(upright).metadata()
  const width = Math.floor(Math.min(1080, meta.width, (meta.height * 3) / 4))
  return sharp(upright)
    .resize(width, Math.round((width * 4) / 3), { fit: 'cover' })
    .jpeg({ quality: 80, mozjpeg: true })
    .toBuffer()
}

const readJson = async (file) => JSON.parse(await readFile(path.join(root, file), 'utf8'))

const raw = await readJson('data/raw/서울시 체육시설 공공서비스예약 정보.json')
const review = await readJson('data/demo-facility-review.json')
const urls = new Map(raw.DATA.map((row) => [row.svcid, row.imgurl]))

await mkdir(outDir, { recursive: true })
let failed = 0
for (const { name, image } of review.facilities) {
  if (!image) continue
  const target = path.join(outDir, path.basename(image.file))
  if (await stat(target).catch(() => null)) continue
  try {
    const response = await fetch(urls.get(image.sourceServiceId), {
      signal: AbortSignal.timeout(60_000),
    })
    const type = response.headers.get('content-type') ?? ''
    if (!response.ok || !type.startsWith('image/'))
      throw new Error(`HTTP ${response.status} ${type}`)
    await writeFile(target, await toPortrait(Buffer.from(await response.arrayBuffer())))
    console.log(`saved ${image.file} ${name}`)
  } catch (error) {
    failed += 1
    console.error(`failed ${name}: ${error.message}`)
  }
}
if (failed > 0) process.exitCode = 1
