# Changelog

## [2.2.1](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v2.2.0...faro-react-native-v2.2.1) (2026-12-30)


### Bug Fixes

* **android:** keep compileSdkVersion floor of 34 ([21b0425](https://github.com/grafana/faro-react-native-sdk/commit/21b04257d8ff3cd6dfd700493b32dac3a3db2a77))
* **deps:** update npm-dependencies ([77a209a](https://github.com/grafana/faro-react-native-sdk/commit/77a209ad0311c1345c1db075b98b38bd97149178))
* **deps:** update patch updates ([#338](https://github.com/grafana/faro-react-native-sdk/issues/338)) ([a0b2b78](https://github.com/grafana/faro-react-native-sdk/commit/a0b2b78e6af09b55a737cf7f80071b9df9e491ec))
* **react-native:** stop waiting for a warm start frame after a minute ([#335](https://github.com/grafana/faro-react-native-sdk/issues/335)) ([fd6f89d](https://github.com/grafana/faro-react-native-sdk/commit/fd6f89d0d3a4b05a9098da571c47e920409db480))

## [2.2.0](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v2.1.0...faro-react-native-v2.2.0) (2026-12-15)

### Features

- **react-native:** count Android frames per screen visit ([#327](https://github.com/grafana/faro-react-native-sdk/issues/327)) ([0f8bb2f](https://github.com/grafana/faro-react-native-sdk/commit/0f8bb2fb346a6a724182ed1ba0c0f5ec0528119b))

### Bug Fixes

- **deps:** add @eslint/js and preserve error causes for ESLint 10 ([9b05879](https://github.com/grafana/faro-react-native-sdk/commit/9b05879e0e477640009d2ad52223ebbd63c157b9))

## [2.1.0](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v2.0.1...faro-react-native-v2.1.0) (2026-12-09)

### Features

- **crash-reporting:** send the exit reason in the crash exception context ([#315](https://github.com/grafana/faro-react-native-sdk/issues/315)) ([d6f7cd1](https://github.com/grafana/faro-react-native-sdk/commit/d6f7cd1709d61a1bb22ff32d9d74d37ae156f5e5))

### Bug Fixes

- **deps:** drop obsolete resolution pins, move tar to 8 ([#309](https://github.com/grafana/faro-react-native-sdk/issues/309)) ([9566389](https://github.com/grafana/faro-react-native-sdk/commit/95663890f96277c85118b11d5b45070c3ae4345a))
- **deps:** update dependency org.robolectric:robolectric to v4.18.1 ([#281](https://github.com/grafana/faro-react-native-sdk/issues/281)) ([4eee8c5](https://github.com/grafana/faro-react-native-sdk/commit/4eee8c58fbc0f853b0c7e297d951b4afe8e2ecf0))
- **react-native:** bound tombstone parsing memory and test the export path ([#318](https://github.com/grafana/faro-react-native-sdk/issues/318)) ([a453f40](https://github.com/grafana/faro-react-native-sdk/commit/a453f40f2e0cc14b3cfba5a9cd2c6208563d5597))
- **react-native:** report Android native crashes with large tombstones ([#316](https://github.com/grafana/faro-react-native-sdk/issues/316)) ([c6573b5](https://github.com/grafana/faro-react-native-sdk/commit/c6573b58b0120ad5011f91984fe25ecc757c92dc)), closes [#314](https://github.com/grafana/faro-react-native-sdk/issues/314)
- **react-native:** treat a cut-off thread entry as a truncated tombstone ([#320](https://github.com/grafana/faro-react-native-sdk/issues/320)) ([03b2237](https://github.com/grafana/faro-react-native-sdk/commit/03b2237602c0892103fd9522a78a9c6b807a2585))

## [2.0.1](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v2.0.0...faro-react-native-v2.0.1) (2026-12-02)

### Bug Fixes

- **deps:** update patch updates ([#271](https://github.com/grafana/faro-react-native-sdk/issues/271)) ([091ddba](https://github.com/grafana/faro-react-native-sdk/commit/091ddba525a5b3bcd00312fa9dc2353e8568916b))

## [2.0.0](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.6.0...faro-react-native-v2.0.0) (2026-11-24)

### ⚠ BREAKING CHANGES

- **performance:** report visible process CPU and memory events ([#284](https://github.com/grafana/faro-react-native-sdk/issues/284))

### Features

- **performance:** report visible process CPU and memory events ([#284](https://github.com/grafana/faro-react-native-sdk/issues/284)) ([76e12d5](https://github.com/grafana/faro-react-native-sdk/commit/76e12d52b19f02e7d7be029826c04488ca487a97))

### Bug Fixes

- **meta:** send the metadata from the time of the crash with a recovered crash ([570a41a](https://github.com/grafana/faro-react-native-sdk/commit/570a41a891002adc2d90871c36bf9c93d0e1a9e5))
- **react-native:** exclude inactive time from iOS frame counts ([#285](https://github.com/grafana/faro-react-native-sdk/issues/285)) ([76303d7](https://github.com/grafana/faro-react-native-sdk/commit/76303d70d53f7c345e8a3aa3174e24df60fd84cb))

## [1.6.0](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.5.0...faro-react-native-v1.6.0) (2026-11-23)

### Features

- **meta:** add battery, thermal and network opt-out groups ([60630cb](https://github.com/grafana/faro-react-native-sdk/commit/60630cb0ca950dbde1dd2eafa8b1d43f68f3186b))
- **meta:** drop network.reachable from the dynamic fields ([3dda50e](https://github.com/grafana/faro-react-native-sdk/commit/3dda50e767c252e8361fd2b69727251ef0d6b292))
- **meta:** keep dynamic device fields current ([87f582b](https://github.com/grafana/faro-react-native-sdk/commit/87f582b7e01e28a1b40fae9139d99d0f0fd7221b))
- **meta:** read the connection subtype with READ_BASIC_PHONE_STATE on Android 13+ ([557ac9d](https://github.com/grafana/faro-react-native-sdk/commit/557ac9d459e67a7afd07a754c7e1c2c01c6d2f1a))

### Bug Fixes

- clear connectivity timeouts and isolate test requests ([c71551b](https://github.com/grafana/faro-react-native-sdk/commit/c71551b53e44eec105be648a292e1c2cf8c12b75))
- **deps:** update dependency com.google.protobuf:protobuf-gradle-plugin to v0.10.1 ([39e557c](https://github.com/grafana/faro-react-native-sdk/commit/39e557cfb52a328075b92958bbeefed90b03bc50))
- **frames:** stop monitoring when instrumentation is removed ([d233f00](https://github.com/grafana/faro-react-native-sdk/commit/d233f00cd56f39d464975878055aefc9b05295e1))
- **meta:** address review findings ([ca857b1](https://github.com/grafana/faro-react-native-sdk/commit/ca857b1b265591d6997cb6661c0836ce57936795))
- **meta:** check dynamic device flags under the lock on Android ([b60a9e5](https://github.com/grafana/faro-react-native-sdk/commit/b60a9e532ed0f8c9341bb62afc2b90189347220d))
- **meta:** drop the iOS internet check from the dynamic network fields ([4870206](https://github.com/grafana/faro-react-native-sdk/commit/4870206503266c358401fd923147530467543a7f))
- **meta:** keep the native groups of the running instance when initializeFaro is called again ([ca7122c](https://github.com/grafana/faro-react-native-sdk/commit/ca7122c9439bb40d38f2b4fa7a160a50c552e4e3))
- **meta:** leave iOS battery monitoring on when the battery group stops ([1403ca1](https://github.com/grafana/faro-react-native-sdk/commit/1403ca17389c3b1e496d450b8bb2de497395931b))
- **meta:** stop dynamic device collectors when the last runtime detaches ([5577e7a](https://github.com/grafana/faro-react-native-sdk/commit/5577e7a28067dca81e943ec1f57818a505f7b82f))
- **meta:** strip relaunch values from buffered crashes and poll telephony off the JS thread ([9c49da0](https://github.com/grafana/faro-react-native-sdk/commit/9c49da05cb29eb39371efba233259353ebcc341f))
- **meta:** update the connection type and reachability together ([5f299b2](https://github.com/grafana/faro-react-native-sdk/commit/5f299b2215b7624a93371cefcc5233d8e83b79ad))
- **offline:** replay cached telemetry and store it when sends fail ([#269](https://github.com/grafana/faro-react-native-sdk/issues/269)) ([fff15cc](https://github.com/grafana/faro-react-native-sdk/commit/fff15ccd4f337cca7cb16d2fb9e8c38953fae2c4))
- **react-native:** find the Swift header when built as a framework ([#243](https://github.com/grafana/faro-react-native-sdk/issues/243)) ([7730381](https://github.com/grafana/faro-react-native-sdk/commit/77303818e0036140e1d591d69611aadc592157c3)), closes [#135](https://github.com/grafana/faro-react-native-sdk/issues/135)
- **react-native:** report React Native prerelease versions correctly ([#268](https://github.com/grafana/faro-react-native-sdk/issues/268)) ([aec9d65](https://github.com/grafana/faro-react-native-sdk/commit/aec9d65d4510b40a288d9241faa151262f8389b4))
- **react-native:** skip resource PerformanceObserver registration on affected React Native versions ([#267](https://github.com/grafana/faro-react-native-sdk/issues/267)) ([baaf317](https://github.com/grafana/faro-react-native-sdk/commit/baaf3173f87ffac86c4de051a9dd67ae888e1a26))
- **startup:** handle interruptions and lifecycle cleanup ([16d8d14](https://github.com/grafana/faro-react-native-sdk/commit/16d8d14a3f32cc2626d889dd52af5ab1f404b949))
- **startup:** rebind reused instrumentation ([65df7fd](https://github.com/grafana/faro-react-native-sdk/commit/65df7fd8ae858fb986f86aaa14c3578ef0f443e8))
- **startup:** validate durations and use performance.now for warm starts ([3971d63](https://github.com/grafana/faro-react-native-sdk/commit/3971d63b41dc139fc7cc5a54e9bf9212f38d249d))

### Upgrade Notes

- Rebuild the iOS and Android apps after upgrading to include the new native code (`pod install` on iOS, a Gradle build on Android).
- On Android, the SDK manifest now adds the normal, install-time `ACCESS_NETWORK_STATE` and `READ_BASIC_PHONE_STATE` permissions for dynamic network metadata. Apps that remove these permissions may omit the corresponding fields.

## [1.5.0](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.4.3...faro-react-native-v1.5.0) (2026-10-28)

### Features

- **meta:** add Android API level, CPU architecture, screen size and density, and total device memory to typed meta ([d5a517a](https://github.com/grafana/faro-react-native-sdk/commit/d5a517a8da42f99f755d52d3428dfbac9f97bf8b))

### Bug Fixes

- **meta:** stop sending device type on iOS and Android, because Android has no reliable phone or tablet signal ([d5a517a](https://github.com/grafana/faro-react-native-sdk/commit/d5a517a8da42f99f755d52d3428dfbac9f97bf8b))

## [1.4.3](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.4.2...faro-react-native-v1.4.3) (2026-10-21)

### Bug Fixes

- **deps:** patch vulnerable development tooling ([fdb310c](https://github.com/grafana/faro-react-native-sdk/commit/fdb310ca9cd51424eb5ee9f77957536afe5bf925))
- **security/medium/:** update dependency ip-address to v10.7.1 [security] ([dbfd302](https://github.com/grafana/faro-react-native-sdk/commit/dbfd302eb895e4f6ba8832e3f1cb915670a5fa92))

## [1.4.2](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.4.1...faro-react-native-v1.4.2) (2026-10-19)

### Bug Fixes

- **react-native:** honor the batching config ([#227](https://github.com/grafana/faro-react-native-sdk/issues/227)) ([1f938e2](https://github.com/grafana/faro-react-native-sdk/commit/1f938e291fd5ab379d3c07d51947b7a50f48ef10))
- **react-native:** omit bare Apple family model names ([6415701](https://github.com/grafana/faro-react-native-sdk/commit/6415701e78c6bbcb31f105e52e1c8f725d10f2ca)), closes [#209](https://github.com/grafana/faro-react-native-sdk/issues/209)
- **react-native:** report correct device and SDK metadata ([3d06f8a](https://github.com/grafana/faro-react-native-sdk/commit/3d06f8ab0ddf3a171849e965bc5d312d2b7ff426)), closes [#209](https://github.com/grafana/faro-react-native-sdk/issues/209)

### Upgrade Notes

- The `react-native-device-info` dependency was upgraded from `^11.1.0` to `^15.0.2`. It is a native module. If your app also depends on `react-native-device-info` directly, upgrade it to `^15` and rebuild the native apps (`pod install` on iOS, a Gradle build on Android). With an older copy in the app, iOS can lose the device model name for newer iPhones.

## [1.4.1](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.4.0...faro-react-native-v1.4.1) (2026-09-25)

### Bug Fixes

- **react-native:** preserve configured app metadata during initialization ([#208](https://github.com/grafana/faro-react-native-sdk/issues/208)) ([7fa2aac](https://github.com/grafana/faro-react-native-sdk/commit/7fa2aacdea0b351baea7545124a30a79f9c8e28b))

## [1.4.0](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.3.1...faro-react-native-v1.4.0) (2026-09-24)

### Features

- **android:** persist recovered crash session context ([e7efd33](https://github.com/grafana/faro-react-native-sdk/commit/e7efd33d76e3b04df583d9797c1347ae631bbaa3))
- **deps:** upgrade React Native to 0.87.1 to remove the image-size CVE ([#199](https://github.com/grafana/faro-react-native-sdk/issues/199)) ([acd6708](https://github.com/grafana/faro-react-native-sdk/commit/acd67089ab6880eae508f21511d15e69419dda3f))
- **session:** add explicit linked reset ([066a386](https://github.com/grafana/faro-react-native-sdk/commit/066a3861fc9c72c753826f8fc816c1dae7c4a865))
- **session:** add explicit linked reset ([fcb9420](https://github.com/grafana/faro-react-native-sdk/commit/fcb9420256b3cea909d5e5fa7736b40601e26e3a))
- **session:** align persistent cold starts ([f317b1b](https://github.com/grafana/faro-react-native-sdk/commit/f317b1bcb7eb96727eece9c4fafc7edb98f838ea))
- **session:** classify meaningful activity ([7330269](https://github.com/grafana/faro-react-native-sdk/commit/73302699c9c5897a55b907aeb4ddb5ec2dda17ab))
- **session:** classify meaningful activity ([92ac9ac](https://github.com/grafana/faro-react-native-sdk/commit/92ac9ac938d3233c61e5b99df065db0a6243ebee))
- **session:** detect direct interactions ([f155ed7](https://github.com/grafana/faro-react-native-sdk/commit/f155ed7ba45c05cd7bfd45db62d6a94d91846709))
- **session:** detect direct interactions ([d94b362](https://github.com/grafana/faro-react-native-sdk/commit/d94b3624aef23d0fb8257267713056c2aa445b05))
- **session:** isolate persistence by process ([60fb538](https://github.com/grafana/faro-react-native-sdk/commit/60fb53875c95c0b8d1507505157c52b65ffd2349))
- **session:** isolate persistence by process ([d877e21](https://github.com/grafana/faro-react-native-sdk/commit/d877e21d53d024803b3ee97503522cebd494cec6))
- **session:** persist and link cold-start sessions ([924822a](https://github.com/grafana/faro-react-native-sdk/commit/924822a25d00df6cc6b863fe47d23724049506c8))

### Bug Fixes

- address follow-up review on frozen frame monitoring ([c6c62df](https://github.com/grafana/faro-react-native-sdk/commit/c6c62dfe9261b1492f3d3d5f739ef5295b21699d))
- address PR review for frozen frame threshold alignment ([bfdb40c](https://github.com/grafana/faro-react-native-sdk/commit/bfdb40c243a8ae9552c0805154762f0ef26eee19))
- align frozen frame threshold with Android Vitals (700ms) ([a22eabd](https://github.com/grafana/faro-react-native-sdk/commit/a22eabd4600783bbddac4e9b1e912c23228d957d))
- align frozen frame threshold with Android Vitals (700ms) ([27a4b71](https://github.com/grafana/faro-react-native-sdk/commit/27a4b71a10f3a23adc645b20c815a4cb93e56d8a))
- **android:** avoid duplicate protobuf source registration ([#202](https://github.com/grafana/faro-react-native-sdk/issues/202)) ([68b49b8](https://github.com/grafana/faro-react-native-sdk/commit/68b49b869d1119df2d49e2067ff846a8df31070f))
- **crash-reporting:** harden iOS crash replay ([e39b345](https://github.com/grafana/faro-react-native-sdk/commit/e39b34526efb3dfa74769e165ff317a9ebc0d0b0))
- **crash-reporting:** harden recovered crash replay ([22a3d81](https://github.com/grafana/faro-react-native-sdk/commit/22a3d8154ade4721baad54d774e7119acb643164))
- **crash-reporting:** preserve iOS crash sessions ([56a3d14](https://github.com/grafana/faro-react-native-sdk/commit/56a3d14ef326a1a9ef68add64e909be217bdcb16))
- **crash-reporting:** preserve original Android crash sessions ([330ed41](https://github.com/grafana/faro-react-native-sdk/commit/330ed41ca62d96247348050fb61017b931a16b8e))
- **crash-reporting:** preserve original iOS crash sessions ([726ffac](https://github.com/grafana/faro-react-native-sdk/commit/726ffac2152631a3b99ac87575a50257c77b5aae))
- **crash-reporting:** replay crashes with original sessions ([62a8fd6](https://github.com/grafana/faro-react-native-sdk/commit/62a8fd65ce172ffc16de7eb0d192a5a57c6e6174))
- **crash-reporting:** separate replay and accounting sessions ([01c29b4](https://github.com/grafana/faro-react-native-sdk/commit/01c29b4355298b378977ab00af8546bf05dbb8c9))
- **crash-reporting:** skip uncorrelated recovered crashes ([43191f9](https://github.com/grafana/faro-react-native-sdk/commit/43191f99befce2b7d9bf37ba800071f0d0634d75))
- **deps:** update dependency androidx.test:core to v1.7.0 ([#171](https://github.com/grafana/faro-react-native-sdk/issues/171)) ([bb6b9bd](https://github.com/grafana/faro-react-native-sdk/commit/bb6b9bdbe36a6a0295c26ff1222e059b7880d710))
- **deps:** update dependency com.google.protobuf:protobuf-gradle-plugin to v0.10.0 ([#172](https://github.com/grafana/faro-react-native-sdk/issues/172)) ([c54fea2](https://github.com/grafana/faro-react-native-sdk/commit/c54fea2ad323f881a094535f6e0fd5e818ae280c))
- **deps:** update dependency org.jetbrains.kotlin:kotlin-stdlib to v1.9.25 ([#174](https://github.com/grafana/faro-react-native-sdk/issues/174)) ([b19090a](https://github.com/grafana/faro-react-native-sdk/commit/b19090adb729ecb92c3bf9b1c8daa38b895a3335))
- **deps:** update dependency org.robolectric:robolectric to v4.17 ([#173](https://github.com/grafana/faro-react-native-sdk/issues/173)) ([284de8c](https://github.com/grafana/faro-react-native-sdk/commit/284de8cb422a648de637780970a42967c19d7307))
- **deps:** update protobuf monorepo to v3.25.9 ([#131](https://github.com/grafana/faro-react-native-sdk/issues/131)) ([beca920](https://github.com/grafana/faro-react-native-sdk/commit/beca9201d1a46ce4ac9d0feb86424994fc9ccaa5))
- **react-native:** construct the session manager once ([eb5ee70](https://github.com/grafana/faro-react-native-sdk/commit/eb5ee70550b1fef28f51ae30e5efc1f7388a94c7))
- **react-native:** construct the session manager once ([c93cbbd](https://github.com/grafana/faro-react-native-sdk/commit/c93cbbdd7433f16a8c8f6eb56c11080e26d12a43)), closes [#160](https://github.com/grafana/faro-react-native-sdk/issues/160)
- **react-native:** normalize session meta so the persistence sync converges ([84ad3e3](https://github.com/grafana/faro-react-native-sdk/commit/84ad3e33f128c993cb0f8a9f12300dc2a61516f9))
- **react-native:** stop session meta sync from re-entering itself ([326c7d5](https://github.com/grafana/faro-react-native-sdk/commit/326c7d5cabce07f8b610b0b9c4228e99a61138bb))
- **react-native:** stop session meta sync from re-entering itself ([d0fb4a7](https://github.com/grafana/faro-react-native-sdk/commit/d0fb4a759b40571df05c8eacfcdb3d33f8633fe6)), closes [#139](https://github.com/grafana/faro-react-native-sdk/issues/139)
- **react-native:** support react-native-mmkv v4 (createMMKV) for persistent sessions ([72a549b](https://github.com/grafana/faro-react-native-sdk/commit/72a549b012bc1acb50a2c84fa78a5e330485fc0a))
- **react-native:** support react-native-mmkv v4 (createMMKV) for persistent sessions ([bd24e8b](https://github.com/grafana/faro-react-native-sdk/commit/bd24e8b781682757aa73d11c9981d3de8d50537b)), closes [#138](https://github.com/grafana/faro-react-native-sdk/issues/138)
- **security/medium/packages/react-native/android:** update dependency org.jetbrains.kotlin:kotlin-gradle-plugin to v2 [security] ([#192](https://github.com/grafana/faro-react-native-sdk/issues/192)) ([78e36d2](https://github.com/grafana/faro-react-native-sdk/commit/78e36d250cdc50042f8412afbedd56d2f5d63a4b))
- **session:** clarify persistence ownership lifetime ([8c0628b](https://github.com/grafana/faro-react-native-sdk/commit/8c0628bfe2a38bfb720804124ac50bf149e7680e))
- **session:** clean up metadata listeners ([05d5205](https://github.com/grafana/faro-react-native-sdk/commit/05d52056557ca6d61258b4d3a29e5b2152407974))
- **session:** clean up metadata listeners ([8465c5d](https://github.com/grafana/faro-react-native-sdk/commit/8465c5d523ee7d685640a38957cf9905852ed3fc))
- **session:** hand off retained hooks safely ([3e34ace](https://github.com/grafana/faro-react-native-sdk/commit/3e34ace24777e25179d8f07c226fb7079599cf16))
- **session:** harden cleanup ownership ([ef62b15](https://github.com/grafana/faro-react-native-sdk/commit/ef62b15d3e95afc5a66af568e14ba90881dbec78))
- **session:** harden persistent session state ([c71dfb1](https://github.com/grafana/faro-react-native-sdk/commit/c71dfb13166f7b5e647842a38bca280cb6c1b3b5))
- **session:** harden process persistence ownership ([17c558e](https://github.com/grafana/faro-react-native-sdk/commit/17c558ee53c6b65f21a03bf2f9ba3aea729bb06a))
- **session:** keep explicit reset atomic ([ad825bc](https://github.com/grafana/faro-react-native-sdk/commit/ad825bce345eed8c86cd10faf884c44e8a096f17))
- **session:** preserve crash sampling on teardown ([8411501](https://github.com/grafana/faro-react-native-sdk/commit/8411501337b65087c767ecef359c360f1a34c3f1))
- **session:** preserve queued sampling on teardown ([8e0efce](https://github.com/grafana/faro-react-native-sdk/commit/8e0efce6b9c1762894135a459a1b16a857559fce))
- **session:** preserve teardown attribution ([641f52b](https://github.com/grafana/faro-react-native-sdk/commit/641f52bb754195b4200b2334386a7c88088c1bf2))
- **session:** tighten activity and recovery behavior ([bdf30b2](https://github.com/grafana/faro-react-native-sdk/commit/bdf30b218d3a62c52711f883536502fcb813fcf0))
- **session:** tighten direct activity tracking ([fb88bb3](https://github.com/grafana/faro-react-native-sdk/commit/fb88bb3b01c26d56037a380589090f555faa02f9))
- **transport:** skip empty batches ([d5cf530](https://github.com/grafana/faro-react-native-sdk/commit/d5cf5309a904fb6417a4e8a6ccd8b7e59f8abf6c))

## [1.3.1](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.3.0...faro-react-native-v1.3.1) (2026-07-15)

### Bug Fixes

- **deps:** remediate dependency vulnerabilities ([#124](https://github.com/grafana/faro-react-native-sdk/issues/124)) ([bb81fdc](https://github.com/grafana/faro-react-native-sdk/commit/bb81fdc610349bdfd51b423a031023dc64983a2c))

## [1.3.0](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.2.1...faro-react-native-v1.3.0) (2026-06-30)

### Features

- **react-native:** align structured mobile meta ([39ac76b](https://github.com/grafana/faro-react-native-sdk/commit/39ac76b5cceb4c87fe8a9f148a6b1762ebb33b68))
- **react-native:** Android crash stack parsing, symbols bundle id, and Gradle bundle-id upload ([cbc52ea](https://github.com/grafana/faro-react-native-sdk/commit/cbc52ea3f36c397b80f4825c0af3686b47b69f3a))
- **react-native:** Android crash/ANR symbolication, bundle id, and native stack delivery ([5c77c8e](https://github.com/grafana/faro-react-native-sdk/commit/5c77c8eb31ed957c0fc48c8da9ebe15e68b2fea3))
- **react-native:** populate structured mobile meta fields ([271bcad](https://github.com/grafana/faro-react-native-sdk/commit/271bcad1aa341b5b1af0eeca396dfd8cf9f87246))
- **react-native:** populate structured mobile meta fields ([88082e0](https://github.com/grafana/faro-react-native-sdk/commit/88082e00c91357fb658d400358f1ca90bf4da427))

### Bug Fixes

- **android:** add security warning for sourcemaps.config.json and gitignore entry ([44d66ca](https://github.com/grafana/faro-react-native-sdk/commit/44d66ca04b0e7e8bb7f092a117c48292ef696a64))
- **android:** address PR review on ANR dedupe, secrets, and crash skip ([9be04c0](https://github.com/grafana/faro-react-native-sdk/commit/9be04c0dfcca444cd44d579d978e7ee6e2445223))
- **android:** export NDK tombstone backtraces and native stack frames for CRASH_NATIVE ([37deaf6](https://github.com/grafana/faro-react-native-sdk/commit/37deaf65cd4ef6f6d249e2e4126f6d524bdabe86))
- **anr,crash:** durable ANR delivery and cleaner Android crash replay ([05041a1](https://github.com/grafana/faro-react-native-sdk/commit/05041a1fc647bbb2eaa6eada3141fdb92a528b96))
- **anr:** clear in-progress flag when main thread recovers during extended wait ([80f7e35](https://github.com/grafana/faro-react-native-sdk/commit/80f7e35e6ccbc1115aa09fc0351a2db5eceb8a6f))
- **anr:** normalize main-thread stacks for R8 retrace and structured frames ([0424a31](https://github.com/grafana/faro-react-native-sdk/commit/0424a31b3637ced2574dcebb2c7075e6f27a315c))
- **anr:** report historical ANRs from ApplicationExitInfo with deduped delive ([0496e62](https://github.com/grafana/faro-react-native-sdk/commit/0496e62f0115dd6a41426018adf3d30e4eb9ca69))
- **crash:** clarify crash trace unavailable warning message ([7fe14c2](https://github.com/grafana/faro-react-native-sdk/commit/7fe14c21f581ad2ced8355bb978774d3206bde29))
- **crash:** clear stale crash traces when timestamp delta exceeds threshold ([4f2e62f](https://github.com/grafana/faro-react-native-sdk/commit/4f2e62f3f14c5a5826bf5b27a4603387decd1926))
- **crash:** improve exit-info titles and exclude duplicate ANR replay ([e641cae](https://github.com/grafana/faro-react-native-sdk/commit/e641caed1c36563fa5b5c1fdae905176a68bf3f7))
- **crash:** improve exit-info titles and exclude duplicate ANR replay ([ecae37d](https://github.com/grafana/faro-react-native-sdk/commit/ecae37d65891fa1ab3587bb21ccc8b1546701f26))
- **crash:** make FaroUncaughtExceptionHandler internal ([7ef7c2e](https://github.com/grafana/faro-react-native-sdk/commit/7ef7c2e84029e90a334a56b7789af56f282d2f30))
- lint and test errors ([a975c46](https://github.com/grafana/faro-react-native-sdk/commit/a975c4650e8079547a3a0cc3b1acf3c647bf4f2d))
- resolve lint failures in native tombstone crash reporting ([2d4e495](https://github.com/grafana/faro-react-native-sdk/commit/2d4e495c932fe62daf2f39686a53d6be0ceef1da))
- resolve test failures after main merge ([b501b22](https://github.com/grafana/faro-react-native-sdk/commit/b501b22541e7b5b5ba8e081ecf4a060b0d435b17))

## [1.2.1](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.2.0...faro-react-native-v1.2.1) (2026-06-03)

### Bug Fixes

- **react-native:** capture real exit code in iOS source map upload warning ([cd1e199](https://github.com/grafana/faro-react-native-sdk/commit/cd1e1999feaed171ad1ae6b783c7e21f810be979))
- **react-native:** do not fail iOS Release build on source map upload errors ([6373026](https://github.com/grafana/faro-react-native-sdk/commit/637302606e8e113b7f6f68a06f1ae20b49731004))
- **react-native:** do not fail iOS Release build on source map upload errors ([a8f2cdc](https://github.com/grafana/faro-react-native-sdk/commit/a8f2cdc638e5c38f7eff774e2e512b01ef07afa6))

## [1.2.0](https://github.com/grafana/faro-react-native-sdk/compare/faro-react-native-v1.1.0...faro-react-native-v1.2.0) (2026-05-26)

### Features

- add js hermes simbolification support for RN ([d6ded03](https://github.com/grafana/faro-react-native-sdk/commit/d6ded03e157b417669923ec59324c35c9ae0ff49))
- configure release please to manage release of both packages ([6ccb29f](https://github.com/grafana/faro-react-native-sdk/commit/6ccb29ff5010887ec2516fd8f0e75a800b806b0d))
- configure release please to manage release of both packages ([71d6ac1](https://github.com/grafana/faro-react-native-sdk/commit/71d6ac13813e5c6c34271aeb2fa468beedb6021d))
- **react-native:** autolink Hermes composed source map upload on Android and iOS ([d74342b](https://github.com/grafana/faro-react-native-sdk/commit/d74342b2de863f8a0e5b3630aaf5b9740a1dbbf1))
- **react-native:** Hermes JS symbolication and autolinked composed source map upload ([81582e1](https://github.com/grafana/faro-react-native-sdk/commit/81582e1c2c644cfaa6fca00d540f7126793ee216))

### Bug Fixes

- lint ([6ad07cc](https://github.com/grafana/faro-react-native-sdk/commit/6ad07ccb6e8feb9359aa2a3c06f6e3571c301fb9))
- lint errors ([883cb12](https://github.com/grafana/faro-react-native-sdk/commit/883cb12822ea369b419222dd24dc25c817498dde))
- **react-native:** gate Android upload on bundle success and load Xcode env before FARO\_\* checks ([252e7a5](https://github.com/grafana/faro-react-native-sdk/commit/252e7a5869fa5d34faa7bce968b6969b18f8a00d))
- **react-native:** normalize Hermes bundle paths and load Xcode env before map upload ([cd60f41](https://github.com/grafana/faro-react-native-sdk/commit/cd60f41faa7648c6ddb726889fab07669bf59b89))
- remove circular optional peer-dep on tracing ([2e779ae](https://github.com/grafana/faro-react-native-sdk/commit/2e779ae9ef1266c7a7e8b0d07d830ced0709c7dd))
- unblock release-please by breaking workspace dep cycle ([7bf8106](https://github.com/grafana/faro-react-native-sdk/commit/7bf8106eb44b998b75217a8beb01b56d0a011b57))
- update changelog description for each version already released with no data ([3a8d2aa](https://github.com/grafana/faro-react-native-sdk/commit/3a8d2aadb0d96b7a69a2f56aa42beb4eb7f27908))

## [Unreleased]

### Added

- `startNewSession()` for logout, account changes, and custom session boundaries.
  It starts a new linked session immediately, restarts timing and sampling,
  creates `session_start`, and attempts to persist the new record when
  persistence is enabled.
- `FaroSessionActivityBoundary` and `notifySessionActivity()` refresh session
  inactivity for direct interactions without emitting user-action telemetry.
- Process-scoped persistent session chains for Android secondary processes and
  iOS extensions. Telemetry includes `process_name` for correlation, while
  additional React Native runtimes in the same process fall back to in-memory
  sessions instead of writing the same MMKV record concurrently. Ownership is
  released when a native runtime is invalidated, and iOS extensions use MMKV
  multi-process mode when supported.
- Structured mobile payload fields: `meta.device`, `meta.os`,
  `meta.app.installationId`, and `exception.fatal`. Legacy flat
  `session.attributes` device/OS fields are still emitted during migration.
- Hermes release error symbolication: new `releaseBundleFilename` config option
  (must match the Metro plugin source map top-level `file`, e.g.
  `index.android.bundle` or `main.jsbundle`) so error stack frames align with
  uploaded composed maps in Grafana Frontend Observability.
- `meta.app.bundleId` on outgoing payloads via `@grafana/faro-core`
  `getBundleId()` and the Faro bundle id preamble injected at Metro bundle
  time by `@grafana/faro-metro-plugin` (same id as `FARO_BUNDLE_ID` at upload).
- Autolinked composed Hermes source map upload on Android release
  (`faroUploadComposedSourceMapAndroidRelease`) and iOS Release (Xcode build
  phase `[Faro] Upload composed source map (Release)`), invoking
  `@grafana/faro-metro-plugin` when `FARO_BUNDLE_ID` and `FARO_SOURCEMAP_*`
  env vars are set; use `FARO_SKIP_SOURCEMAP_UPLOAD=1` to skip.
- README section documenting the end-to-end symbolication flow (Metro →
  release upload → `meta.app.bundleId` → readable stacks in Grafana).

### Changed

- Persistent sessions now require rebuilding with the updated Faro native
  module. JavaScript-only or OTA upgrades without the process-coordination
  methods fall back to in-memory sessions.
- **Session inactivity now refreshes only for meaningful activity.** Navigation
  and view changes, background-to-foreground returns, and telemetry linked to
  tracked user actions refresh the inactivity window. Passive telemetry still
  checks expiry but no longer keeps a session alive. Apps that relied on generic
  telemetry to extend sessions should opt in to direct touch detection with
  `FaroSessionActivityBoundary`, or explicitly use `notifySessionActivity()`,
  `withFaroUserAction`, or `trackUserAction` for the relevant paths.
- Error stack trace parsing now normalizes Hermes/minified release frame
  `filename` values to the configured release bundle basename instead of
  verbose Hermes labels, matching ingest source map lookup.

### Fixed

- Calling `SessionInstrumentation.destroy()` or `unpatch()` now removes its
  metadata listeners and stops further session rotation or activity processing.
  New telemetry created after teardown is no longer filtered by the removed
  instrumentation. With no replacement active, queued items still apply their
  captured sampling decision and strip internal sampling metadata. Any retained
  hook yields to a replacement session hook on the same Faro instance.
  ([#162](https://github.com/grafana/faro-react-native-sdk/issues/162))
- Session expiry is checked before attribution, so telemetry that triggers a
  rotation carries the new linked session ID instead of the expired one.
- Recovered crashes retain their crash-time session without rotating or
  refreshing the live session. Older crash records without a saved sampling
  decision keep the existing fallback to the live session's sampling decision.
- Android composed source map upload runs only after the release bundle task
  succeeds.
- iOS upload script loads `ios/.xcode.env` / `.xcode.env.local` before
  checking `FARO_*` env vars so Xcode-local configuration is picked up.
- Recovered iOS native crashes retain their crash-time Faro session and remain
  pending until delivery succeeds. Reports without usable crash-time session
  context are discarded instead of being assigned to the restarted session.

### Security

- Added root `.npmrc` and `.yarnrc` to disable package lifecycle scripts when
  npm or Yarn Classic is used, complementing existing Yarn Berry
  `enableScripts: false` configuration.

## [1.1.0](https://github.com/grafana/faro-react-native-sdk/compare/react-native-v1.0.0...react-native-v1.1.0) (2026-05-06)

Released in sync with `@grafana/faro-react-native-tracing@1.1.0` (tracing fixes and W3C propagation landed in the tracing package).

### Bug Fixes

- apply Resource Timing polyfill on all platforms — polyfill `performance.getEntriesByType('resource')` to return `[]` and suppress `Deprecated API for given entry type` warnings on React Native ([#34](https://github.com/grafana/faro-react-native-sdk/pull/34))

### Documentation

- document default `tracingOptions.instrumentationOptions.enableXhrInstrumentation: false` in the README initialization example ([#34](https://github.com/grafana/faro-react-native-sdk/pull/34))

## [1.0.0](https://github.com/grafana/faro-react-native-sdk/compare/react-native-v1.0.0-alpha.1...react-native-v1.0.0) (2026-04-15)

### Bug Fixes

- wait until session device attributes are initialized before initializing Faro to avoid lost data during initialization

## [1.0.0-alpha.1](https://github.com/grafana/faro-react-native-sdk/releases/tag/react-native-v1.0.0-alpha.1) (2026-03-27)

### Features

- initial release of `@grafana/faro-react-native` with error tracking, performance monitoring, session management, navigation tracking, user actions, native iOS/Android modules, and transports
