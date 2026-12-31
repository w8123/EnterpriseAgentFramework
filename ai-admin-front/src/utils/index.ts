/**
 * 获取文件扩展名（不含点号）
 */
export function getFileExtension(fileName: string): string {
  const idx = fileName.lastIndexOf('.')
  return idx >= 0 ? fileName.substring(idx + 1).toLowerCase() : ''
}

/**
 * 判断文件类型是否支持
 */
export function isSupportedFile(fileName: string): boolean {
  const supported = [
    'txt', 'md', 'markdown', 'csv',
    'doc', 'docx', 'pdf', 'pptx', 'xlsx',
    'png', 'jpg', 'jpeg', 'tif', 'tiff', 'bmp', 'webp',
  ]
  return supported.includes(getFileExtension(fileName))
}

/**
 * 格式化字节大小
 */
export function formatFileSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB']
  if (bytes < 1024) return bytes + ' B'
  const i = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)))
  return (bytes / Math.pow(1024, i)).toFixed(1) + ' ' + units[i]
}
