package com.nearbuy.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.bean.copier.CopyOptions;
import cn.hutool.core.util.RandomUtil;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.nearbuy.dto.LoginFormDTO;
import com.nearbuy.dto.Result;
import com.nearbuy.dto.UserDTO;
import com.nearbuy.entity.User;
import com.nearbuy.mapper.UserMapper;
import com.nearbuy.service.IUserService;
import com.nearbuy.utils.RegexUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.nearbuy.utils.RedisConstants.*;
import static com.nearbuy.utils.SystemConstants.USER_NICK_NAME_PREFIX;

/**
 * <p>
 * 服务实现类
 * </p>
 *
 * @since 2021-12-22
 */
@Service
@Slf4j
public class UserServiceImpl extends ServiceImpl<UserMapper, User> implements IUserService {


    @Autowired
    private StringRedisTemplate redisTemplate;

    @Override
    public Result sendDuanxin(String phone
   // ,HttpSession session
    ) {


        if (RegexUtils.isPhoneInvalid(phone) || phone.isEmpty() ) {
            return Result.fail("电话号码无效");
        }

        String code = RandomUtil.randomNumbers(6);

       // session.setAttribute();

        //不用session，使用redis
        redisTemplate.opsForValue().set(LOGIN_CODE_KEY+phone, code,LOGIN_CODE_TTL, TimeUnit.MINUTES);


        log.info("发送验证码成功:{}",code);


        return Result.ok();
    }


    //从session改为redis
    @Override
    public Result sendLogin(LoginFormDTO loginForm) {
        //判断电话号码和验证码
        if (RegexUtils.isPhoneInvalid(loginForm.getPhone())) {
            return Result.fail("电话号码无效");
        }

        String code = redisTemplate.opsForValue().get(LOGIN_CODE_KEY + loginForm.getPhone());

        if (!loginForm.getCode().equals(code)){
            return Result.fail("验证码错误");
        }



        //根据phone找数据，找不到就new一个
        User user = query().eq("phone", loginForm.getPhone()).one();

       if (user == null){
           user = createUserWithPhone(loginForm.getPhone());
       }


       //把数据加入到redis中（代替了session）

        String token = RandomUtil.randomString(6);

        String tokenKey = LOGIN_USER_KEY+token;

        UserDTO userDTO = BeanUtil.copyProperties(user, UserDTO.class);
        Map<String,Object> userMap = BeanUtil.beanToMap(userDTO,new HashMap<>(),
                CopyOptions.create().setIgnoreNullValue(true)
                        .setFieldValueEditor((fieldName, fieldValue) ->fieldValue.toString())
                );

        redisTemplate.opsForHash().putAll(tokenKey,userMap);
        redisTemplate.expire(tokenKey,LOGIN_USER_TTL,TimeUnit.MINUTES);

        return Result.ok(token);
    }

    @Override
    public Result sign() {

        return null;
    }


    private User createUserWithPhone(String phone){
        User user = new User();
        user.setPhone(phone);
        user.setNickName(USER_NICK_NAME_PREFIX+ RandomUtil.randomString(10));

        save(user);
        return user;
    }

}
