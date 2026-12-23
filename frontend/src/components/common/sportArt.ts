import ballArt from '@/assets/sport-ball.webp'
import baseballArt from '@/assets/sport-baseball.svg'
import basketballArt from '@/assets/sport-basketball.svg'
import courtArt from '@/assets/sport-court.svg'
import golfArt from '@/assets/sport-golf.svg'
import poolArt from '@/assets/sport-pool.webp'
import shuttleArt from '@/assets/sport-shuttle.webp'
import tableTennisArt from '@/assets/sport-tabletennis.svg'
import tennisArt from '@/assets/sport-tennis.webp'
import volleyballArt from '@/assets/sport-volleyball.svg'

const sportArt: Record<string, string> = {
  테니스장: tennisArt,
  피클볼장: tennisArt,
  풋살장: ballArt,
  축구장: ballArt,
  배드민턴장: shuttleArt,
  수영장: poolArt,
  족구장: ballArt,
  야구장: baseballArt,
  농구장: basketballArt,
  배구장: volleyballArt,
  탁구장: tableTennisArt,
  파크골프장: golfArt,
}

/** 종목 그림. 전용 그림이 없는 종목(체육관 등)은 경기장 그림 */
export function sportArtOf(sports: readonly string[]): string {
  return sports.map((sport) => sportArt[sport]).find(Boolean) ?? courtArt
}
