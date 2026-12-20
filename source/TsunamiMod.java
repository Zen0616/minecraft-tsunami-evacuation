package jp.example.tsunamimod;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

public class TsunamiMod implements ModInitializer {

	public static final String MOD_ID = "tsunami-mod";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	// --- 自動チャンク読み込み（波の先頭より少し前を常時ロード） ---
	private static TicketType waveTicket;
	private static WaveChunkLoader chunkLoader = null;
	private static int chunkWaitTicks = 0;
	private static int totalChunkWaitTicks = 0;

	// --- 津波の実行状態 ---
	private static boolean isRunning = false;
	private static ServerLevel targetLevel = null;
	private static int originX = 0;
	private static int originY = 0;
	private static int startZ = 0;
	private static double forwardX = 0.0;
	private static double forwardZ = 1.0;
	private static double rightX = -1.0;
	private static double rightZ = 0.0;

	// 実行中モードごとのアクティブ設定
	private static boolean isKujukuriMode = false;
	private static boolean useTerrainFollow = false;
	private static int activeHalfWidth = 660;
	private static int activeMaxSteps = 300;
	private static int activeStartStep = 0;

	// 小数ステップ進行管理（時速50km＝13.89m/sの精密再現用）
	private static int currentStep = 0;
	private static double stepFraction = 0.0;
	private static boolean announcedStart = false;

	// 各ステップの水平基準Y（建物へのワープを防ぐ）
	private static int[] stepBaseYCache = new int[2300];
	private static int lastValidBaseY = -59;

	// --- 地震および連動予約の状態 ---
	private static boolean isQuaking = false;
	private static boolean startTsunamiAfterQuake = false;
	private static boolean pendingKujukuriMode = false;
	private static int pendingStartStep = 0;
	private static BlockPos pendingSpawnPos = null;
	private static double pendingForwardX = 0.0;
	private static double pendingForwardZ = 1.0;
	private static ServerLevel quakeLevel = null;
	private static int quakeTicksRemaining = 0;
	private static final Random RANDOM = new Random();

	// --- 共通設定 ---
	private static final int HEIGHT = 10;                    // 最大波高（10ブロック＝10m）
	private static final int QUAKE_DURATION_TICKS = 200;     // 地震の長さ（200ティック＝10秒間）

	// --- 通常モード（/tsunami start・quake）の設定 ---
	private static final int NORMAL_HALF_WIDTH = 660;
	private static final int NORMAL_MAX_STEPS = 300;
	private static final double NORMAL_START_SPEED_MPS = 20.0 / 15.0; // 約 1.33 m/s（時速 4.8 km）
	private static final double NORMAL_END_SPEED_MPS = 20.0 / 40.0;   // 0.50 m/s（時速 1.8 km）

	// --- 九十九里ハザードマップモード（/tsunami kujukuri）の設定 ---
	private static final BlockPos KUJUKURI_COAST_POS = new BlockPos(3437, -59, 2737);
	private static final BlockPos KUJUKURI_KATAGAI_POS = new BlockPos(2137, -25, 1822);
	private static final int KUJUKURI_HALF_WIDTH = 700;          // 左右700ブロック＝計1,401ブロック幅
	private static final int KUJUKURI_KATAGAI_STEP = 1590;       // 海岸→片貝小学校の進行距離（約1,590ブロック）
	private static final int KUJUKURI_MAX_STEPS = 2200;          // 県道122・123号（警戒ライン2）付近で停止
	private static final int KUJUKURI_KATAGAI_DEMO_START = 1390; // デモ用：片貝小学校の200ブロック手前から開始

	// 九十九里の物理速度モデル（海岸時速50kmスタート＋指数減衰 v(x) = v0 * exp(-k/2 * x)）
	private static final double KUJUKURI_V0_MPS = 50.0 / 3.6;    // 海岸初速：時速50.0km（約13.89 m/s）
	private static final double KUJUKURI_DECAY_K = 0.00156;      // 減衰係数 k（片貝小1590mで約4.02m/s＝時速14.5km）
	private static final double KUJUKURI_MIN_SPEED_MPS = 2.0;    // 下限速度：時速7.2km（2.0 m/s）

	@Override
	public void onInitialize() {
		// チャンク自動読み込み用チケットを登録
		waveTicket = Registry.register(
				BuiltInRegistries.TICKET_TYPE,
				id("wave_window"),
				new TicketType(0L, TicketType.FLAG_LOADING | TicketType.FLAG_KEEP_DIMENSION_ACTIVE)
		);
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> stopAll());
		LOGGER.info("Tsunami Mod Loaded!");

		// 1. コマンドの登録
		CommandRegistrationCallback.EVENT.register(
				(dispatcher, registryAccess, environment) -> {
					dispatcher.register(
							Commands.literal("tsunami")
									// --- 通常モード：津波のみ即開始 ---
									.then(Commands.literal("start")
											.executes(context -> {
												ServerLevel level = context.getSource().getLevel();
												ServerPlayer player = context.getSource().getPlayer();
												double[] dir = getHorizontalUnitVector(player);
												BlockPos origin = BlockPos.containing(context.getSource().getPosition());
												BlockPos spawnPos = offsetAlongDirection(origin, dir[0], dir[1], 5.0);

												startNormalTsunami(level, spawnPos, dir[0], dir[1]);
												context.getSource().sendSuccess(
														() -> Component.literal("§b大津波が発生しました！ 向き: " + getDirectionLabel(dir[0], dir[1]) + " / 開始座標: " + spawnPos.toShortString()),
														false
												);
												return 1;
											})
											.then(Commands.argument("pos", BlockPosArgument.blockPos())
													.executes(context -> {
														ServerLevel level = context.getSource().getLevel();
														ServerPlayer player = context.getSource().getPlayer();
														double[] dir = getHorizontalUnitVector(player);
														BlockPos spawnPos = BlockPosArgument.getBlockPos(context, "pos");

														startNormalTsunami(level, spawnPos, dir[0], dir[1]);
														context.getSource().sendSuccess(
																() -> Component.literal("§b指定座標から大津波が発生しました！ 向き: " + getDirectionLabel(dir[0], dir[1]) + " / 開始座標: " + spawnPos.toShortString()),
																false
														);
														return 1;
													})
											)
									)
									// --- 通常モード：地震→津波 ---
									.then(Commands.literal("quake")
											.executes(context -> {
												ServerLevel level = context.getSource().getLevel();
												ServerPlayer player = context.getSource().getPlayer();
												double[] dir = getHorizontalUnitVector(player);
												BlockPos origin = BlockPos.containing(context.getSource().getPosition());
												BlockPos spawnPos = offsetAlongDirection(origin, dir[0], dir[1], 5.0);

												beginQuake(level, spawnPos, dir[0], dir[1], false, 0, true);
												context.getSource().sendSuccess(
														() -> Component.literal("§c§l⚠ 緊急地震速報！揺れの後に津波が襲来します（向き: " + getDirectionLabel(dir[0], dir[1]) + " / 開始座標: " + spawnPos.toShortString() + "）"),
														false
												);
												return 1;
											})
											.then(Commands.argument("pos", BlockPosArgument.blockPos())
													.executes(context -> {
														ServerLevel level = context.getSource().getLevel();
														ServerPlayer player = context.getSource().getPlayer();
														double[] dir = getHorizontalUnitVector(player);
														BlockPos spawnPos = BlockPosArgument.getBlockPos(context, "pos");

														beginQuake(level, spawnPos, dir[0], dir[1], false, 0, true);
														context.getSource().sendSuccess(
																() -> Component.literal("§c§l⚠ 緊急地震速報！揺れの後に津波が襲来します（向き: " + getDirectionLabel(dir[0], dir[1]) + " / 開始座標: " + spawnPos.toShortString() + "）"),
																false
														);
														return 1;
													})
											)
									)
									// --- 九十九里ハザードマップ専用モード ---
									.then(Commands.literal("kujukuri")
											// /tsunami kujukuri quake → 地震のみ10秒間
											.then(Commands.literal("quake")
													.executes(context -> {
														ServerLevel level = context.getSource().getLevel();
														beginQuakeOnly(level);
														context.getSource().sendSuccess(
																() -> Component.literal("§c§l⚠ 緊急地震速報！強い地震が発生しています（10秒間）"),
																false
														);
														return 1;
													})
											)
											// /tsunami kujukuri start → 津波のみ発生（自動チャンク読み込み＋時速50kmスタート＋引き波なし）
											.then(Commands.literal("start")
													.executes(context -> {
														ServerLevel level = context.getSource().getLevel();
														startKujukuriTsunami(level, 0);
														context.getSource().sendSuccess(
																() -> Component.literal("§b九十九里10m津波シミュレーションを海岸から開始しました（初速 時速50km・自動地形読み込み）"),
																false
														);
														return 1;
													})
											)
											// /tsunami kujukuri stop → 地震・津波停止
											.then(Commands.literal("stop")
													.executes(context -> {
														stopAll();
														context.getSource().sendSuccess(
																() -> Component.literal("§e津波・地震を停止しました。"),
																false
														);
														return 1;
													})
											)
											// デモ用：片貝小学校200m手前開始
											.then(Commands.literal("katagai")
													.then(Commands.literal("start")
															.executes(context -> {
																ServerLevel level = context.getSource().getLevel();
																startKujukuriTsunami(level, KUJUKURI_KATAGAI_DEMO_START);
																context.getSource().sendSuccess(
																		() -> Component.literal("§b片貝小学校の200m手前から九十九里津波を開始しました"),
																		false
																);
																return 1;
															})
													)
											)
									)
									// --- 強制停止（/tsunami stop） ---
									.then(Commands.literal("stop")
											.executes(context -> {
												stopAll();
												context.getSource().sendSuccess(
														() -> Component.literal("§e津波・地震を停止しました。"),
														false
												);
												return 1;
											})
									)
					);
				}
		);

		// 2. 毎ティックの地震・津波処理
		ServerTickEvents.END_SERVER_TICK.register(server -> {
			// --- 地震の処理 ---
			if (isQuaking && quakeLevel != null) {
				if (chunkLoader != null) {
					chunkLoader.prepare(pendingStartStep);
				}
				quakeTicksRemaining--;

				for (ServerPlayer player : quakeLevel.players()) {
					if (quakeTicksRemaining % 2 == 0) {
						double dx = (RANDOM.nextDouble() - 0.5) * 0.35;
						double dz = (RANDOM.nextDouble() - 0.5) * 0.35;
						player.push(dx, 0.0, dz);
						player.connection.send(new ClientboundSetEntityMotionPacket(player));
					}

					if (quakeTicksRemaining % 10 == 0) {
						quakeLevel.playSound(
								null,
								player.blockPosition(),
								SoundEvents.LIGHTNING_BOLT_THUNDER,
								SoundSource.AMBIENT,
								0.6f,
								0.5f
						);
						player.sendSystemMessage(Component.literal("§c§l⚠ 地震発生中！"), true);
					}
				}

				if (quakeTicksRemaining <= 0) {
					isQuaking = false;
					for (ServerPlayer player : quakeLevel.players()) {
						player.sendSystemMessage(Component.literal("§e揺れが収まりました。大津波警報が発表されています！"), true);
					}

					if (startTsunamiAfterQuake && pendingSpawnPos != null) {
						startTsunamiAfterQuake = false;
						BlockPos spawnPos = pendingSpawnPos;
						double fx = pendingForwardX;
						double fz = pendingForwardZ;
						boolean kujukuri = pendingKujukuriMode;
						int startStep = pendingStartStep;
						pendingSpawnPos = null;

						if (kujukuri) {
							startKujukuriTsunami(quakeLevel, startStep);
						} else {
							startNormalTsunami(quakeLevel, spawnPos, fx, fz);
							broadcastMessage(quakeLevel, "§b§l🌊 津波が到達しました！（" + getDirectionLabel(fx, fz) + "へ進行）");
						}
					}
				}
			}

			// --- 津波の処理（自動チャンク読み込み＋小数ステップ制御・押し波のみ） ---
			if (!isRunning || targetLevel == null) {
				return;
			}

			// 津波のすぐ前のチャンクを自動読み込み。完了するまで進行を一時待機する
			if (chunkLoader != null && !chunkLoader.prepare(currentStep)) {
				totalChunkWaitTicks++;
				if (++chunkWaitTicks == 100) {
					broadcastMessage(targetLevel, "§e津波前方の地形を自動読み込み中です。読み込み完了後に進行します。");
				}
				if (chunkWaitTicks >= 2400) {
					broadcastMessage(targetLevel, "§c地形の読み込みがタイムアウトしたため津波を停止しました。");
					stopAll();
				}
				return;
			}
			if (chunkWaitTicks >= 100) {
				broadcastMessage(targetLevel, "§a地形の読み込みが完了し、津波の進行を再開しました。");
			}
			chunkWaitTicks = 0;

			if (!announcedStart && isKujukuriMode) {
				announcedStart = true;
				sendKujukuriMilestoneMessage(targetLevel, currentStep);
			}

			// 現在地点の流速（m/s）と1ティックあたりの進行距離（マス）を算出
			double speedMps = getCurrentSpeedMps(currentStep);
			double deltaStep = speedMps / 20.0; // 20ティック = 1秒
			double nextFraction = stepFraction + deltaStep;

			int scanHalfWidth = activeHalfWidth + 2;
			int totalSamples = scanHalfWidth * 4 + 1;
			int startSample = (int) Math.floor(totalSamples * stepFraction);
			int endSample = (int) Math.min(totalSamples, Math.ceil(totalSamples * Math.min(1.0, nextFraction)));

			BlockPos.MutableBlockPos mutablePos = new BlockPos.MutableBlockPos();

			// 【押し波のみ】参考資料の浸水深・浸水範囲のまま水を配置して維持する
			for (int h = 0; h < HEIGHT; h++) {
				int stepForLayer = currentStep - h;
				if (stepForLayer < activeStartStep || stepForLayer >= activeMaxSteps) {
					continue;
				}

				int maxHeightAtStep = getMaxHeightAtStep(stepForLayer);
				if (h >= maxHeightAtStep) {
					continue;
				}

				int baseY = getOrComputeStepBaseY(targetLevel, stepForLayer, mutablePos);
				processAngledStrip(targetLevel, stepForLayer, baseY + h, scanHalfWidth, startSample, endSample, mutablePos);
			}

			if (nextFraction >= 1.0) {
				currentStep++;
				stepFraction = nextFraction - 1.0;
				if (isKujukuriMode) {
					sendKujukuriMilestoneMessage(targetLevel, currentStep);
				}
			} else {
				stepFraction = nextFraction;
			}

			int endStep = isKujukuriMode ? activeMaxSteps : activeMaxSteps + HEIGHT;
			if (currentStep >= endStep) {
				releaseChunkLoader();
				isRunning = false;
			}
		});
	}

	// 海岸からの距離 x（step）に応じた現在の流速（m/s）を返す
	private static double getCurrentSpeedMps(int step) {
		if (isKujukuriMode) {
			double x = Math.max(0, step);
			double v = KUJUKURI_V0_MPS * Math.exp(-0.5 * KUJUKURI_DECAY_K * x);
			return Math.max(KUJUKURI_MIN_SPEED_MPS, v);
		} else {
			double progress = Math.min(1.0, (double) step / Math.max(1, activeMaxSteps - 1));
			return NORMAL_START_SPEED_MPS + (NORMAL_END_SPEED_MPS - NORMAL_START_SPEED_MPS) * progress;
		}
	}

	private static void releaseChunkLoader() {
		if (chunkLoader != null) {
			LOGGER.info("Tsunami chunk loader released (wait ticks: {})", totalChunkWaitTicks);
			chunkLoader.close();
			chunkLoader = null;
		}
		chunkWaitTicks = 0;
		totalChunkWaitTicks = 0;
	}

	private static WaveChunkLoader openChunkLoader(
			ServerLevel level, BlockPos pos, double fx, double fz,
			int halfWidth, int firstStep, int maxSteps, int trailSteps
	) {
		var chunks = level.getChunkSource();
		return new WaveChunkLoader(new WaveChunkLoader.Access() {
			@Override
			public void acquire(int x, int z) {
				chunks.addTicketWithRadius(waveTicket, new ChunkPos(x, z), 0);
			}

			@Override
			public void release(int x, int z) {
				chunks.removeTicketWithRadius(waveTicket, new ChunkPos(x, z), 0);
			}

			@Override
			public boolean ready(int x, int z) {
				return chunks.getChunkNow(x, z) != null;
			}
		}, pos.getX(), pos.getZ(), fx, fz, halfWidth + 2, firstStep, maxSteps, trailSteps);
	}

	private static void stopAll() {
		releaseChunkLoader();
		isRunning = false;
		isQuaking = false;
		quakeTicksRemaining = 0;
		startTsunamiAfterQuake = false;
		pendingSpawnPos = null;
		targetLevel = null;
		quakeLevel = null;
		announcedStart = false;
	}

	// そのステップの水平な基準水位（地面・水面の1マス上）を1回だけ算出してキャッシュする
	private static int getOrComputeStepBaseY(ServerLevel level, int step, BlockPos.MutableBlockPos pos) {
		if (!useTerrainFollow) {
			return originY;
		}
		if (step >= 0 && step < stepBaseYCache.length && stepBaseYCache[step] != Integer.MIN_VALUE) {
			return stepBaseYCache[step];
		}

		// 横幅全体から最大41点をサンプリングし、建物や木の上を除外した「地面の高さ（下位20%）」を採用
		int sampleCount = 41;
		int[] heights = new int[sampleCount];
		int found = 0;

		double baseX = originX + (step + 0.5) * forwardX;
		double baseZ = startZ + (step + 0.5) * forwardZ;

		for (int i = 0; i < sampleCount; i++) {
			double w = -activeHalfWidth + (2.0 * activeHalfWidth * i) / (sampleCount - 1);
			int bx = (int) Math.round(baseX + w * rightX);
			int bz = (int) Math.round(baseZ + w * rightZ);

			if (!level.isLoaded(pos.set(bx, originY, bz))) {
				continue;
			}

			int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
			heights[found++] = surfaceY;
		}

		int computedY;
		if (found > 0) {
			Arrays.sort(heights, 0, found);
			computedY = heights[found / 5];
			if (step > activeStartStep && Math.abs(computedY - lastValidBaseY) > 1) {
				computedY = lastValidBaseY + Integer.signum(computedY - lastValidBaseY);
			}
			lastValidBaseY = computedY;
		} else {
			computedY = lastValidBaseY;
		}

		if (step >= 0 && step < stepBaseYCache.length) {
			stepBaseYCache[step] = computedY;
		}
		return computedY;
	}

	// 九十九里モードの各地点到達アナウンス（現在時速も表示）
	private static void sendKujukuriMilestoneMessage(ServerLevel level, int step) {
		double kmh = getCurrentSpeedMps(step) * 3.6;
		String speedText = String.format("（現在速度: 時速 %.1f km）", kmh);

		if (step == activeStartStep) {
			if (activeStartStep == 0) {
				broadcastMessage(level, "§b§l🌊 大津波が海岸に到達しました！" + speedText);
			} else {
				broadcastMessage(level, "§b§l🌊 津波が片貝小学校の200m手前まで迫っています！直ちに避難してください！" + speedText);
			}
		} else if (step == 800 && activeStartStep <= 800) {
			broadcastMessage(level, "§e⚠ 津波が警戒ライン1を通過しました" + speedText);
		} else if (step == KUJUKURI_KATAGAI_STEP && activeStartStep <= KUJUKURI_KATAGAI_STEP) {
			broadcastMessage(level, "§c⚠ 津波が片貝小学校周辺に到達しました（想定浸水深 0.3〜2.0m）" + speedText);
		} else if (step == KUJUKURI_MAX_STEPS) {
			broadcastMessage(level, "§aℹ 津波は県道122・123号（警戒ライン2）付近で停止しました（浸水した範囲を観察できます）");
		}
	}

	private static void broadcastMessage(ServerLevel level, String message) {
		for (ServerPlayer player : level.players()) {
			player.sendSystemMessage(Component.literal(message), false);
		}
	}

	// 任意の角度に沿って1ステップ分の水平な帯を隙間なく配置する
	private static void processAngledStrip(
			ServerLevel level,
			int targetStep,
			int y,
			int scanHalfWidth,
			int startSample,
			int endSample,
			BlockPos.MutableBlockPos mutablePos
	) {
		for (int subRow = 0; subRow < 2; subRow++) {
			double s = targetStep + (subRow == 0 ? 0.25 : 0.75);
			double baseX = originX + s * forwardX;
			double baseZ = startZ + s * forwardZ;

			int lastBx = Integer.MIN_VALUE;
			int lastBz = Integer.MIN_VALUE;

			for (int i = startSample; i < endSample; i++) {
				double w = -scanHalfWidth + (i * 0.5);
				int bx = (int) Math.round(baseX + w * rightX);
				int bz = (int) Math.round(baseZ + w * rightZ);

				if (bx == lastBx && bz == lastBz) {
					continue;
				}
				lastBx = bx;
				lastBz = bz;

				if (!level.isLoaded(mutablePos.set(bx, y, bz))) {
					continue;
				}

				double dx = bx - originX;
				double dz = bz - startZ;
				int cellStep = (int) Math.floor(dx * forwardX + dz * forwardZ);
				if (cellStep != targetStep) {
					continue;
				}

				double absLat = Math.abs(dx * rightX + dz * rightZ);
				if (absLat > activeHalfWidth + 1.5) {
					continue;
				}

				mutablePos.set(bx, y, bz);

				if (absLat <= activeHalfWidth) {
					applyWaterAt(level, mutablePos);
				} else if (!isKujukuriMode) {
					// 水を残す九十九里モードでは、撤去されない透明壁を作らない
					placeBarrierIfAir(level, mutablePos);
				}
			}
		}
	}

	// 参考資料（九十九里町ハザードマップ）の距離に応じた最大浸水深（ブロック数）を計算
	private static int getMaxHeightAtStep(int step) {
		if (isKujukuriMode) {
			if (step < 800) {
				// 海岸(10m) → 警戒ライン1(3m)
				return 10 - (step * 7 / 800);
			} else if (step < 1550) {
				// 警戒ライン1〜市街地(2〜3m)
				return (step < 1150) ? 3 : 2;
			} else if (step < KUJUKURI_MAX_STEPS) {
				// 片貝小学校周辺〜県道122・123号手前(1m)
				return 1;
			} else {
				return 0;
			}
		} else {
			return Math.max(1, HEIGHT - (step * HEIGHT / activeMaxSteps));
		}
	}

	private static double[] getKujukuriUnitVector() {
		double dx = KUJUKURI_KATAGAI_POS.getX() - KUJUKURI_COAST_POS.getX();
		double dz = KUJUKURI_KATAGAI_POS.getZ() - KUJUKURI_COAST_POS.getZ();
		double len = Math.hypot(dx, dz);
		return new double[]{dx / len, dz / len};
	}

	private static double[] getHorizontalUnitVector(ServerPlayer player) {
		Vec3 look = (player != null) ? player.getLookAngle() : new Vec3(0.0, 0.0, 1.0);
		double len = Math.hypot(look.x, look.z);
		if (len < 1.0e-4) {
			return new double[]{0.0, 1.0};
		}
		return new double[]{look.x / len, look.z / len};
	}

	private static BlockPos offsetAlongDirection(BlockPos origin, double fx, double fz, double distance) {
		int nx = (int) Math.round(origin.getX() + fx * distance);
		int nz = (int) Math.round(origin.getZ() + fz * distance);
		return new BlockPos(nx, origin.getY(), nz);
	}

	private static String getDirectionLabel(double fx, double fz) {
		double deg = (Math.toDegrees(Math.atan2(fx, -fz)) + 360.0) % 360.0;
		String[] names = {"北", "北東", "東", "南東", "南", "南西", "西", "北西"};
		int idx = (int) Math.floor((deg + 22.5) / 45.0) % 8;
		return names[idx] + " (" + Math.round(deg) + "°)";
	}

	// 建物や地形を一切壊さず、空気と草花だけを水に置き換える
	private static void applyWaterAt(ServerLevel level, BlockPos pos) {
		BlockState state = level.getBlockState(pos);
		if (canWaterReplace(state)) {
			level.setBlock(pos, Blocks.WATER.defaultBlockState(), Block.UPDATE_CLIENTS);
		}
	}

	private static boolean canWaterReplace(BlockState state) {
		if (state.isAir()) {
			return true;
		}
		if (state.is(Blocks.WATER) || state.is(Blocks.BARRIER)) {
			return false;
		}
		String name = state.toString();
		return name.contains("short_grass")
				|| name.contains("tall_grass")
				|| name.contains("fern")
				|| name.contains("flower")
				|| name.contains("dandelion")
				|| name.contains("poppy")
				|| name.contains("bush")
				|| name.contains("snow");
	}

	private static void placeBarrierIfAir(ServerLevel level, BlockPos pos) {
		if (level.getBlockState(pos).isAir()) {
			level.setBlock(pos, Blocks.BARRIER.defaultBlockState(), Block.UPDATE_CLIENTS);
		}
	}

	// 地震のみ10秒間実行（津波は自動開始しない）
	private static void beginQuakeOnly(ServerLevel level) {
		stopAll();
		quakeLevel = level;
		quakeTicksRemaining = QUAKE_DURATION_TICKS;
		pendingSpawnPos = null;
		startTsunamiAfterQuake = false;
		isQuaking = true;
	}

	private static void beginQuake(ServerLevel level, BlockPos spawnPos, double fx, double fz, boolean kujukuri, int startStep, boolean autoStartTsunami) {
		stopAll();
		if (autoStartTsunami) {
			chunkLoader = openChunkLoader(
					level, spawnPos, fx, fz,
					kujukuri ? KUJUKURI_HALF_WIDTH : NORMAL_HALF_WIDTH,
					startStep,
					kujukuri ? KUJUKURI_MAX_STEPS : NORMAL_MAX_STEPS,
					HEIGHT - 1
			);
		}
		quakeLevel = level;
		quakeTicksRemaining = QUAKE_DURATION_TICKS;
		pendingSpawnPos = spawnPos;
		pendingForwardX = fx;
		pendingForwardZ = fz;
		pendingKujukuriMode = kujukuri;
		pendingStartStep = startStep;
		startTsunamiAfterQuake = autoStartTsunami;
		isQuaking = true;
	}

	private static void startNormalTsunami(ServerLevel level, BlockPos pos, double fx, double fz) {
		isKujukuriMode = false;
		useTerrainFollow = false;
		activeHalfWidth = NORMAL_HALF_WIDTH;
		activeMaxSteps = NORMAL_MAX_STEPS;
		activeStartStep = 0;

		initWaveState(level, pos, fx, fz, 0);
	}

	private static void startKujukuriTsunami(ServerLevel level, int startStep) {
		double[] dir = getKujukuriUnitVector();
		isKujukuriMode = true;
		useTerrainFollow = true;
		activeHalfWidth = KUJUKURI_HALF_WIDTH;
		activeMaxSteps = KUJUKURI_MAX_STEPS;
		activeStartStep = startStep;

		initWaveState(level, KUJUKURI_COAST_POS, dir[0], dir[1], startStep);
	}

	private static void initWaveState(ServerLevel level, BlockPos pos, double fx, double fz, int startStep) {
		boolean warmed = chunkLoader != null && !isRunning && !isQuaking && quakeLevel == level && pendingSpawnPos == null;
		if (!warmed) {
			stopAll();
			chunkLoader = openChunkLoader(level, pos, fx, fz, activeHalfWidth, startStep, activeMaxSteps, HEIGHT - 1);
		}
		quakeLevel = null;
		targetLevel = level;
		originX = pos.getX();
		originY = pos.getY();
		startZ = pos.getZ();
		forwardX = fx;
		forwardZ = fz;
		rightX = -fz;
		rightZ = fx;
		currentStep = startStep;
		stepFraction = 0.0;
		announcedStart = false;
		lastValidBaseY = pos.getY();
		Arrays.fill(stepBaseYCache, Integer.MIN_VALUE);
		isRunning = true;
	}

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	// 波の先頭〜32ブロック先（約2チャンク先）を自動読み込みし、通過後は自動解放する内部クラス
	private static final class WaveChunkLoader {
		interface Access {
			void acquire(int x, int z);
			void release(int x, int z);
			boolean ready(int x, int z);
		}

		private final Access access;
		private final int ox, oz, width, first, end, trail;
		private final double fx, fz;
		private final Set<Long> held = new HashSet<>();
		private final List<Long> required = new ArrayList<>();
		private final List<Long> ahead = new ArrayList<>();
		private int planned = -1;

		private static final int LOOKAHEAD = 32; // 先頭から32ブロック（2チャンク）先まで先読み
		private static final int BUDGET = 16;    // 1ティックあたりの最大新規ロード要求数

		WaveChunkLoader(Access a, int x, int z, double dx, double dz, int w, int start, int max, int tail) {
			access = a;
			ox = x;
			oz = z;
			fx = dx;
			fz = dz;
			width = w;
			first = start;
			end = max;
			trail = tail;
		}

		private static long key(int x, int z) {
			return ((long) x << 32) | (z & 0xffffffffL);
		}

		private static int x(long k) {
			return (int) (k >> 32);
		}

		private static int z(long k) {
			return (int) k;
		}

		private void plan(int step) {
			int front = Math.min(end - 1, step);
			int back = Math.min(front, Math.max(first, step - trail));
			int lead = Math.min(end - 1, step + LOOKAHEAD);

			required.clear();
			ahead.clear();
			Set<Long> keep = new HashSet<>();

			double a = back - 13;
			double b = lead + 14;
			double w = width + 14;

			int minX = (int) Math.floor((ox + Math.min(a * fx, b * fx) - w * Math.abs(fz) - 7.5) / 16.0);
			int maxX = (int) Math.ceil((ox + Math.max(a * fx, b * fx) + w * Math.abs(fz) - 7.5) / 16.0);
			int minZ = (int) Math.floor((oz + Math.min(a * fz, b * fz) - w * Math.abs(fx) - 7.5) / 16.0);
			int maxZ = (int) Math.ceil((oz + Math.max(a * fz, b * fz) + w * Math.abs(fx) - 7.5) / 16.0);

			for (int cx = minX; cx <= maxX; cx++) {
				for (int cz = minZ; cz <= maxZ; cz++) {
					double dx = cx * 16 + 7.5 - ox;
					double dz = cz * 16 + 7.5 - oz;
					double along = dx * fx + dz * fz;
					if (along < a || along > b || Math.abs(dz * fx - dx * fz) > w) {
						continue;
					}
					long k = key(cx, cz);
					keep.add(k);
					if (along <= front + 14) {
						required.add(k);
					} else {
						ahead.add(k);
					}
				}
			}

			held.removeIf(k -> {
				if (keep.contains(k)) {
					return false;
				}
				access.release(x(k), z(k));
				return true;
			});
			planned = step;
		}

		boolean prepare(int step) {
			if (planned != step) {
				plan(step);
			}
			int budget = BUDGET;
			for (List<Long> group : List.of(required, ahead)) {
				for (long k : group) {
					if (budget == 0) {
						break;
					}
					if (!held.contains(k)) {
						access.acquire(x(k), z(k));
						held.add(k);
						budget--;
					}
				}
			}
			for (long k : required) {
				if (!held.contains(k) || !access.ready(x(k), z(k))) {
					return false;
				}
			}
			return true;
		}

		void close() {
			for (long k : held) {
				access.release(x(k), z(k));
			}
			held.clear();
			required.clear();
			ahead.clear();
			planned = -1;
		}
	}
}